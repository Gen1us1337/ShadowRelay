package org.shadowrelay.platform.windows;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.shadowrelay.core.config.ClientConfig;
import org.shadowrelay.core.config.IpRules;
import org.shadowrelay.core.log.Log;
import org.shadowrelay.core.net.FrameRelay;
import org.shadowrelay.core.stats.RelayStats;
import org.shadowrelay.core.tunnel.TunnelClient;

/**
 * Windows 透明 IP 拦截模式（WinDivert + 用户态 TCP NAT 重写）。
 *
 * <p>核心机制：WinDivert 捕获 outbound IPv4 TCP。命中 IP/CIDR 规则的新 SYN 会被登记到 NAT 表，
 * 随后改写为"源=原始目标、目的=本机原始源地址、目的端口=relayPort"的入站包回注给本机 TCP 栈，
 * 由本地 relay ServerSocket 用普通 Socket 接住；relay 主动发出的响应包（源端口 relayPort）
 * 再被改写成"来自原始目标、回到原始源 IP/端口"的入站包交还应用。带外 TLS 隧道复用
 * TunnelClient.openIpv4，将字节流转到服务端；服务端按 IPv4/CIDR 白名单转发。
 *
 * <p>只处理公网 IPv4 目标的 TCP 规则；未命中规则的包原样回注。需要管理员权限和
 * WinDivert.dll / WinDivert64.sys（同目录）。</p>
 */
public final class WindowsTransparentProxy implements AutoCloseable {
    private static final int ADDRESS_SIZE = WinDivertNative.ADDRESS_SIZE;
    private static final int MAX_PACKET = WinDivertNative.MAX_PACKET_SIZE;
    private static final int FIN = 0x01;
    private static final int SYN = 0x02;
    private static final int RST = 0x04;
    private static final int ACK = 0x10;

    private final ClientConfig validatedConfig;
    private final Path windivertDir;
    private final TunnelClient tunnelClient;
    private final RelayStats stats = new RelayStats();
    private final int frameBytes;
    private final int maxConnections;
    private final long idleNanos;
    private final long connectTimeoutNanos;
    private final Map<FlowKey, NatEntry> flows = new HashMap<>();
    private final Map<RelayKey, NatEntry> relayMap = new HashMap<>();
    private final Set<Socket> relaySockets = ConcurrentHashMap.newKeySet();
    private final Object natLock = new Object();
    private volatile RuleSet rules;
    private volatile boolean running;
    private final List<Capture> captures = new ArrayList<>();
    private final Map<IpRules.Cidr, Capture> targetCaptures = new HashMap<>();
    private Capture baseCapture;
    private ServerSocket relayServer;
    private volatile int relayPort;
    private Thread acceptThread;
    private Thread sweeperThread;
    private long lastDropLogNanos;
    private long lastSendErrorLogNanos;

    public WindowsTransparentProxy(ClientConfig config, String token) throws IOException {
        this(config, token, defaultWindivertDirectory());
    }

    public WindowsTransparentProxy(ClientConfig config, String token, Path windivertDir) {
        this.validatedConfig = config.validate();
        this.windivertDir = windivertDir.toAbsolutePath().normalize();
        this.tunnelClient = new TunnelClient(this.validatedConfig, token);
        this.frameBytes = this.validatedConfig.limits.frameBytes;
        this.maxConnections = this.validatedConfig.limits.maxConnections;
        this.idleNanos = Math.max(30_000L, this.validatedConfig.timeouts.idleMs) * 1_000_000L;
        this.connectTimeoutNanos = this.validatedConfig.timeouts.connectMs * 1_000_000L;
        this.rules = RuleSet.from(this.validatedConfig);
    }

    /** 启动 WinDivert 拦截、本地 relay 监听、收包/RST 清理线程。 */
    public synchronized void start() throws IOException {
        if (running) {
            return;
        }
        String os = System.getProperty("os.name", "").toLowerCase(java.util.Locale.ROOT);
        if (!os.contains("win")) {
            throw new IOException("透明 IP 模式当前仅支持 Windows 客户端（WinDivert）；Linux 客户端请使用浏览器代理模式");
        }
        ServerSocket listener = new ServerSocket();
        listener.setReuseAddress(true);
        listener.bind(new InetSocketAddress("0.0.0.0", 0), 256);
        this.relayServer = listener;
        this.relayPort = listener.getLocalPort();
        this.running = true;
        try {
            // 仅抓 relay 自己发出的响应包（源端口=relayPort），不碰其它出站流量。
            baseCapture = openCapture(null, "outbound and ip and tcp and tcp.SrcPort == " + relayPort,
                    "shadowrelay-windivert-relay");
            for (IpRules.Cidr cidr : rules.cidrs()) {
                if (!targetCaptures.containsKey(cidr)) {
                    openCapture(cidr, targetFilterFor(cidr), "shadowrelay-windivert-rule");
                }
            }
            this.acceptThread = Thread.ofPlatform().daemon(true).name("shadowrelay-transparent-accept")
                    .start(this::acceptLoop);
            this.sweeperThread = Thread.ofPlatform().daemon(true).name("shadowrelay-transparent-sweeper")
                    .start(this::sweeperLoop);
            Log.info("透明 IP 模式已启动：WinDivert 按规则抓包（" + captures.size()
                    + " 个过滤器），本地 relay 0.0.0.0:" + relayPort
                    + "（仅接受已登记 NAT 对端的注入连接），IP/CIDR 规则 " + rules.logged()
                    + "，端口 " + rules.ports() + "，需要管理员权限");
        } catch (IOException | RuntimeException e) {
            this.running = false;
            closeCaptures();
            try {
                listener.close();
            } catch (IOException ignored) {
            }
            this.relayServer = null;
            this.relayPort = 0;
            if (e instanceof IOException io) {
                throw io;
            }
            throw new IOException("启动透明 IP 模式失败：" + safeMessage(e), e);
        }
    }

    /** 运行期间热替换透明 IP/CIDR 规则；新增 CIDR 动态打开新的 WinDivert 过滤器，无需重启进程。 */
    public synchronized void updateRules(ClientConfig updated) throws IOException {
        ClientConfig validated = updated.validate();
        RuleSet next = RuleSet.from(validated);
        if (running) {
            List<IpRules.Cidr> additions = new ArrayList<>();
            for (IpRules.Cidr cidr : next.cidrs()) {
                if (targetCaptures.containsKey(cidr)) {
                    continue;
                }
                for (IpRules.Cidr existing : targetCaptures.keySet()) {
                    if (overlap(existing, cidr)) {
                        throw new IOException("新 IP/CIDR 规则 " + cidrLabel(cidr)
                                + " 与本次运行中曾启用的抓包范围重叠；请断开后重新连接再启用该规则");
                    }
                }
                additions.add(cidr);
            }
            List<Capture> opened = new ArrayList<>();
            try {
                for (IpRules.Cidr cidr : additions) {
                    opened.add(openCapture(cidr, targetFilterFor(cidr), "shadowrelay-windivert-rule"));
                }
            } catch (IOException | RuntimeException e) {
                for (Capture capture : opened) {
                    closeCapture(capture);
                }
                if (e instanceof IOException io) {
                    throw io;
                }
                throw new IOException("打开新 IP 规则的 WinDivert 过滤器失败：" + safeMessage(e), e);
            }
        }
        this.rules = next;
        Log.info("透明 IP 模式规则已热更新：IP/CIDR " + next.logged() + "，端口 " + next.ports()
                + (running ? "（活动 WinDivert 过滤器 " + captures.size() + " 个）" : ""));
    }

    private Capture openCapture(IpRules.Cidr cidr, String filter, String threadName) throws IOException {
        WinDivertNative nativeHandle = new WinDivertNative(windivertDir, filter);
        Capture capture = new Capture(cidr, nativeHandle, filter);
        captures.add(capture);
        if (cidr != null) {
            targetCaptures.put(cidr, capture);
        }
        try {
            capture.thread = Thread.ofPlatform().daemon(true).name(threadName)
                    .start(() -> packetLoop(nativeHandle));
        } catch (RuntimeException e) {
            captures.remove(capture);
            if (cidr != null) {
                targetCaptures.remove(cidr, capture);
            }
            nativeHandle.dispose();
            throw e;
        }
        return capture;
    }

    private String targetFilterFor(IpRules.Cidr cidr) {
        long mask = cidr.mask() & 0xFFFFFFFFL;
        int start = cidr.network();
        int end = (int) ((start & 0xFFFFFFFFL) | (~mask & 0xFFFFFFFFL));
        return "outbound and ip and tcp and tcp.SrcPort != " + relayPort
                + " and ip.DstAddr >= " + IpRules.formatIpv4(start)
                + " and ip.DstAddr <= " + IpRules.formatIpv4(end);
    }

    public int relayPort() {
        return relayPort;
    }

    public RelayStats stats() {
        return stats;
    }

    public boolean isRunning() {
        return running;
    }

    @Override
    public synchronized void close() {
        if (!running && captures.isEmpty() && relayServer == null) {
            return;
        }
        running = false;
        for (Capture capture : captures) {
            capture.nativeHandle.signalShutdown();
        }
        if (relayServer != null) {
            try {
                relayServer.close();
            } catch (IOException ignored) {
            }
        }
        for (Socket socket : relaySockets) {
            abortSocket(socket);
        }
        Thread accept = acceptThread;
        Thread sweeper = sweeperThread;
        if (sweeper != null) {
            sweeper.interrupt();
        }
        join(accept, 1_500);
        join(sweeper, 1_500);
        closeCaptures();
        relayServer = null;
        acceptThread = null;
        sweeperThread = null;
        synchronized (natLock) {
            for (NatEntry entry : flows.values()) {
                entry.retired = true;
                Socket socket = entry.relaySocket.getAndSet(null);
                if (socket != null) {
                    abortSocket(socket);
                }
            }
            flows.clear();
            relayMap.clear();
        }
        relaySockets.clear();
        Log.info("透明 IP 模式已停止");
    }

    private void closeCaptures() {
        List<Capture> snapshot = new ArrayList<>(captures);
        for (Capture capture : snapshot) {
            capture.nativeHandle.signalShutdown();
        }
        for (Capture capture : snapshot) {
            join(capture.thread, 2_500);
        }
        for (Capture capture : snapshot) {
            capture.nativeHandle.dispose();
        }
        captures.clear();
        targetCaptures.clear();
        baseCapture = null;
    }

    private void closeCapture(Capture capture) {
        if (capture == null) {
            return;
        }
        captures.remove(capture);
        if (capture.cidr != null) {
            targetCaptures.remove(capture.cidr, capture);
        }
        capture.nativeHandle.signalShutdown();
        join(capture.thread, 2_500);
        capture.nativeHandle.dispose();
    }

    // ------------------------------------------------------------ packet loop

    private void packetLoop(WinDivertNative nativeHandle) {
        byte[] packet = new byte[MAX_PACKET];
        byte[] address = new byte[ADDRESS_SIZE];
        int receiveErrors = 0;
        while (running) {
            int length;
            try {
                length = nativeHandle.receive(packet, address);
            } catch (IOException e) {
                if (running) {
                    Log.error("透明 IP 模式收包失败：" + e.getMessage());
                }
                break;
            }
            if (length < 0) {
                if (!running || nativeHandle.isShutdownRequested()) {
                    break;
                }
                receiveErrors++;
                if (receiveErrors == 1) {
                    Log.warn("WinDivertRecv 返回错误（码 " + nativeHandle.lastReceiveError() + "），准备重试");
                }
                if (receiveErrors >= 3) {
                    Log.error("透明 IP 模式收包连续失败，已停止；请查看日志并重新连接");
                    break;
                }
                try {
                    Thread.sleep(50);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                }
                continue;
            }
            receiveErrors = 0;
            try {
                handlePacket(nativeHandle, packet, length, address);
            } catch (IOException e) {
                logSendError("透明模式发送/校验和失败：" + e.getMessage());
            } catch (RuntimeException e) {
                logSendError("透明模式处理包异常：" + e.getMessage());
            }
        }
    }

    private void handlePacket(WinDivertNative nativeHandle, byte[] packet, int length, byte[] address)
            throws IOException {
        if (length < 20) {
            sendUnmodified(nativeHandle, packet, length, address);
            return;
        }
        int versionIhl = packet[0] & 0xFF;
        if ((versionIhl >>> 4) != 4) {
            sendUnmodified(nativeHandle, packet, length, address);
            return;
        }
        int ihl = (versionIhl & 0x0F) * 4;
        int totalLen = getU16(packet, 2);
        if (ihl < 20 || totalLen < ihl + 20 || totalLen > length || length < ihl + 20
                || (packet[9] & 0xFF) != 6) {
            sendUnmodified(nativeHandle, packet, length, address);
            return;
        }
        int flagsFrag = getU16(packet, 6);
        if ((flagsFrag & 0x2000) != 0 || (flagsFrag & 0x1FFF) != 0) {
            // 分片 TCP 不是主路线可处理的对象，原样放行。
            sendUnmodified(nativeHandle, packet, length, address);
            return;
        }
        int tcpOffset = ihl;
        int tcpDataOffset = ((packet[tcpOffset + 12] & 0xF0) >>> 4) * 4;
        if (tcpDataOffset < 20 || tcpOffset + tcpDataOffset > length) {
            sendUnmodified(nativeHandle, packet, length, address);
            return;
        }
        int srcIp = IpRules.fromBytes(packet, 12);
        int dstIp = IpRules.fromBytes(packet, 16);
        int srcPort = getU16(packet, tcpOffset);
        int dstPort = getU16(packet, tcpOffset + 2);
        if (srcPort == relayPort) {
            handleRelayResponse(nativeHandle, packet, length, address, tcpOffset, srcIp, dstIp, srcPort, dstPort);
        } else {
            handleAppOutbound(nativeHandle, packet, length, address, tcpOffset, srcIp, dstIp, srcPort, dstPort);
        }
    }

    private void handleAppOutbound(WinDivertNative nativeHandle, byte[] packet, int length, byte[] address, int tcpOffset,
                                   int srcIp, int dstIp, int srcPort, int dstPort) throws IOException {
        int seq = getIntBE(packet, tcpOffset + 4);
        int tcpFlags = packet[tcpOffset + 13] & 0xFF;
        boolean syn = (tcpFlags & SYN) != 0;
        boolean ack = (tcpFlags & ACK) != 0;
        FlowKey key = new FlowKey(srcIp, srcPort, dstIp, dstPort);
        NatEntry entry;
        synchronized (natLock) {
            long now = System.nanoTime();
            entry = flows.get(key);
            if (entry != null && syn && !ack && entry.initialSeq != seq) {
                // 源端口被复用为新连接：解除旧映射并中止旧 relay 连接。
                Socket old = unlinkLocked(entry);
                if (old != null) {
                    abortSocket(old);
                }
                entry = null;
            }
            if (entry == null) {
                if (!syn || ack || !rules.matches(dstIp, dstPort)) {
                    sendUnmodified(nativeHandle, packet, length, address);
                    return;
                }
                if (flows.size() >= maxConnections) {
                    logDropRateLimited("透明 NAT 表已满（上限 " + maxConnections + "），丢弃新的命中连接 "
                            + IpRules.formatIpv4(srcIp) + ":" + srcPort + " -> "
                            + IpRules.formatIpv4(dstIp) + ":" + dstPort);
                    return;
                }
                RelayKey relayKey = new RelayKey(dstIp, srcPort);
                if (relayMap.containsKey(relayKey)) {
                    logDropRateLimited("透明 NAT 中继键冲突，丢弃 SYN：" + IpRules.formatIpv4(dstIp) + ":"
                            + srcPort);
                    return;
                }
                entry = new NatEntry(key, relayKey, seq, now);
                flows.put(key, entry);
                relayMap.put(relayKey, entry);
                Log.info("透明 NAT 新建 " + IpRules.formatIpv4(srcIp) + ":" + srcPort + " -> "
                        + IpRules.formatIpv4(dstIp) + ":" + dstPort + "（relay 端口 " + relayPort + "）");
                Log.info("透明诊断 NAT 新建 addressBits=0x"
                        + Integer.toHexString(addressBits(address)) + " tcpFlags=0x"
                        + Integer.toHexString(tcpFlags) + " seq=" + Integer.toUnsignedString(seq)
                        + " ifIdx=" + getIntLE(address, 16) + " subIfIdx=" + getIntLE(address, 20));
            }
            entry.lastActivityNanos = now;
            if ((tcpFlags & FIN) != 0) {
                entry.appFinSeen = true;
                if (entry.relayFinSeen && entry.closeDeadlineNanos == 0) {
                    entry.closeDeadlineNanos = now + 2_000_000_000L;
                }
            }
            if ((tcpFlags & RST) != 0) {
                entry.closeDeadlineNanos = now + 1_000_000_000L;
            }
            // 应用出站包 → 伪入站包（源=原始目标，目的=本机原始源 IP，目的端口=relayPort）。
            putIntBE(packet, 12, entry.key.dstIp);
            putIntBE(packet, 16, entry.key.srcIp);
            putU16(packet, tcpOffset + 2, relayPort);
        }
        setOutboundBit(address, false);
        sendModified(nativeHandle, packet, length, address);
    }

    private void handleRelayResponse(WinDivertNative nativeHandle, byte[] packet, int length, byte[] address, int tcpOffset,
                                     int srcIp, int dstIp, int srcPort, int dstPort) throws IOException {
        NatEntry entry;
        synchronized (natLock) {
            entry = relayMap.get(new RelayKey(dstIp, dstPort));
            if (entry == null || entry.retired || entry.key.srcIp != srcIp) {
                sendUnmodified(nativeHandle, packet, length, address);
                return;
            }
            long now = System.nanoTime();
            entry.lastActivityNanos = now;
            int tcpFlags = packet[tcpOffset + 13] & 0xFF;
            if ((tcpFlags & FIN) != 0) {
                entry.relayFinSeen = true;
                if (entry.appFinSeen && entry.closeDeadlineNanos == 0) {
                    entry.closeDeadlineNanos = now + 2_000_000_000L;
                }
            }
            if ((tcpFlags & RST) != 0) {
                entry.closeDeadlineNanos = now + 1_000_000_000L;
            }
            // relay 响应包（源=本机原始源 IP:relayPort，目的=原始目标 IP:原始客户端端口）
            // → 回给原应用：源=原始目标 IP:原始目标端口，目的=原始客户端 IP:原始端口。
            putIntBE(packet, 12, entry.key.dstIp);
            putU16(packet, tcpOffset, entry.key.dstPort);
            putIntBE(packet, 16, entry.key.srcIp);
        }
        setOutboundBit(address, false);
        sendModified(nativeHandle, packet, length, address);
    }

    private void sendUnmodified(WinDivertNative nativeHandle, byte[] packet, int length, byte[] address)
            throws IOException {
        if (!nativeHandle.sendPacket(packet, length, address)) {
            logSendError("WinDivertSend 原样回注失败（码 " + nativeHandle.lastSendError() + "）");
        }
    }

    private void sendModified(WinDivertNative nativeHandle, byte[] packet, int length, byte[] address)
            throws IOException {
        if (!nativeHandle.calculateChecksums(packet, length, address)) {
            logSendError("WinDivert 校验和计算失败（丢弃修改后的包）");
            return;
        }
        Log.info("透明诊断 回注改写包 addressBits=0x" + Integer.toHexString(addressBits(address))
                + " IPv4=" + IpRules.formatIpv4(IpRules.fromBytes(packet, 12)) + " -> "
                + IpRules.formatIpv4(IpRules.fromBytes(packet, 16)) + " srcPort="
                + getU16(packet, (packet[0] & 0x0F) * 4) + " dstPort="
                + getU16(packet, (packet[0] & 0x0F) * 4 + 2));
        boolean sent = nativeHandle.sendPacket(packet, length, address);
        if (!sent) {
            logSendError("WinDivertSend 改写回注失败（码 " + nativeHandle.lastSendError() + "）");
        }
    }

    private static int addressBits(byte[] address) {
        return (address[8] & 0xFF) | ((address[9] & 0xFF) << 8)
                | ((address[10] & 0xFF) << 16) | ((address[11] & 0xFF) << 24);
    }

    private static int getIntLE(byte[] p, int offset) {
        return (p[offset] & 0xFF) | ((p[offset + 1] & 0xFF) << 8)
                | ((p[offset + 2] & 0xFF) << 16) | ((p[offset + 3] & 0xFF) << 24);
    }

    // ------------------------------------------------------------ relay accept / tunnel

    private void acceptLoop() {
        while (running) {
            Socket socket;
            try {
                socket = relayServer.accept();
            } catch (IOException e) {
                if (running) {
                    Log.warn("透明 relay accept 失败：" + safeMessage(e));
                }
                break;
            }
            relaySockets.add(socket);
            boolean started = false;
            NatEntry entry = null;
            try {
                if (!(socket.getInetAddress() instanceof java.net.Inet4Address)) {
                    abortSocket(socket);
                    relaySockets.remove(socket);
                    continue;
                }
                int remoteIp = IpRules.fromBytes(socket.getInetAddress().getAddress(), 0);
                int remotePort = socket.getPort();
                synchronized (natLock) {
                    entry = relayMap.get(new RelayKey(remoteIp, remotePort));
                    if (entry == null || entry.retired || flows.get(entry.key) != entry) {
                        Log.info("透明诊断 relay 忽略未登记对端 " + socket.getRemoteSocketAddress());
                        abortSocket(socket);
                        relaySockets.remove(socket);
                        continue;
                    }
                    if (socket.getLocalAddress() == null
                            || IpRules.fromBytes(socket.getLocalAddress().getAddress(), 0) != entry.key.srcIp) {
                        Log.info("透明诊断 relay 拒绝本地地址不匹配的对端 " + socket.getRemoteSocketAddress());
                        abortSocket(socket);
                        relaySockets.remove(socket);
                        continue;
                    }
                    if (!entry.relaySocket.compareAndSet(null, socket)) {
                        abortSocket(socket);
                        relaySockets.remove(socket);
                        continue;
                    }
                }
                socket.setTcpNoDelay(true);
                socket.setSoTimeout(validatedConfig.timeouts.idleMs);
                stats.connectionOpened();
                started = true;
                NatEntry acceptedEntry = entry;
                Thread.ofVirtual().name("shadowrelay-transparent-relay").start(() -> serveRelay(acceptedEntry, socket));
            } catch (IOException | RuntimeException e) {
                Log.warn("透明 relay 接收入站连接失败：" + safeMessage(e));
                if (entry != null) {
                    entry.relaySocket.compareAndSet(socket, null);
                }
                abortSocket(socket);
                relaySockets.remove(socket);
                if (started) {
                    stats.connectionClosed(false);
                }
            }
        }
    }

    private void serveRelay(NatEntry entry, Socket local) {
        boolean established = false;
        TunnelClient.TunnelSession session = null;
        String target = IpRules.formatIpv4(entry.key.dstIp) + ":" + entry.key.dstPort;
        try {
            long connId = tunnelClient.newConnectionId();
            String id = Long.toUnsignedString(connId, 16);
            session = tunnelClient.openIpv4(IpRules.formatIpv4(entry.key.dstIp), entry.key.dstPort, connId);
            established = true;
            Log.info("透明连接 #" + id + " 已放行：" + IpRules.formatIpv4(entry.key.srcIp) + ":"
                    + entry.key.srcPort + " -> " + target);
            FrameRelay.Outcome outcome = FrameRelay.relay(local, session.socket(), session.framesIn(),
                    session.framesOut(), frameBytes, "tr-" + id, stats.upCounter(), stats.downCounter());
            Log.debug("透明连接 #" + id + " 正常结束，上行=" + outcome.rawToFramesBytes()
                    + "B，下行=" + outcome.framesToRawBytes() + "B");
        } catch (IOException | RuntimeException e) {
            Log.warn("透明连接打开/中继失败：" + IpRules.formatIpv4(entry.key.srcIp) + ":"
                    + entry.key.srcPort + " -> " + target + "：" + safeMessage(e));
            abortSocket(local);
        } finally {
            if (session != null) {
                session.close();
            }
            if (established) {
                closeQuietly(local);
            } else {
                abortSocket(local);
            }
            relaySockets.remove(local);
            entry.relaySocket.compareAndSet(local, null);
            synchronized (natLock) {
                if (!entry.retired) {
                    entry.lastActivityNanos = System.nanoTime();
                    if (entry.closeDeadlineNanos == 0) {
                        entry.closeDeadlineNanos = System.nanoTime() + 2_000_000_000L;
                    }
                }
            }
            stats.connectionClosed(established);
        }
    }

    private void sweeperLoop() {
        while (running) {
            try {
                Thread.sleep(500);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            }
            long now = System.nanoTime();
            List<Socket> abortList = new ArrayList<>();
            synchronized (natLock) {
                List<NatEntry> expired = new ArrayList<>();
                for (NatEntry entry : flows.values()) {
                    if ((entry.closeDeadlineNanos > 0 && now >= entry.closeDeadlineNanos)
                            || now - entry.lastActivityNanos > idleNanos) {
                        expired.add(entry);
                    }
                }
                for (NatEntry entry : expired) {
                    Socket socket = unlinkLocked(entry);
                    if (socket != null) {
                        abortList.add(socket);
                    }
                }
            }
            for (Socket socket : abortList) {
                abortSocket(socket);
            }
        }
    }

    /** 调用方必须持有 natLock。 */
    private Socket unlinkLocked(NatEntry entry) {
        flows.remove(entry.key, entry);
        relayMap.remove(entry.relayKey, entry);
        entry.retired = true;
        entry.closeDeadlineNanos = 0;
        return entry.relaySocket.getAndSet(null);
    }

    // ------------------------------------------------------------ helpers

    private void logDropRateLimited(String message) {
        long now = System.nanoTime();
        if (now - lastDropLogNanos > 1_000_000_000L) {
            lastDropLogNanos = now;
            Log.warn(message);
        }
    }

    private void logSendError(String message) {
        long now = System.nanoTime();
        if (now - lastSendErrorLogNanos > 1_000_000_000L) {
            lastSendErrorLogNanos = now;
            Log.warn(message);
        }
    }

    private static int getU16(byte[] p, int offset) {
        return ((p[offset] & 0xFF) << 8) | (p[offset + 1] & 0xFF);
    }

    private static int getIntBE(byte[] p, int offset) {
        return ((p[offset] & 0xFF) << 24) | ((p[offset + 1] & 0xFF) << 16)
                | ((p[offset + 2] & 0xFF) << 8) | (p[offset + 3] & 0xFF);
    }

    private static void putIntBE(byte[] p, int offset, int value) {
        p[offset] = (byte) (value >>> 24);
        p[offset + 1] = (byte) (value >>> 16);
        p[offset + 2] = (byte) (value >>> 8);
        p[offset + 3] = (byte) value;
    }

    private static void putU16(byte[] p, int offset, int value) {
        p[offset] = (byte) (value >>> 8);
        p[offset + 1] = (byte) value;
    }

    /** WinDivert 的 UINT32 bitfield 为小端：bit 17 = Outbound。 */
    private static void setOutboundBit(byte[] address, boolean outbound) {
        int bits = (address[8] & 0xFF) | ((address[9] & 0xFF) << 8)
                | ((address[10] & 0xFF) << 16) | ((address[11] & 0xFF) << 24);
        if (outbound) {
            bits |= (1 << 17);
        } else {
            bits &= ~(1 << 17);
        }
        address[8] = (byte) bits;
        address[9] = (byte) (bits >>> 8);
        address[10] = (byte) (bits >>> 16);
        address[11] = (byte) (bits >>> 24);
    }

    private static boolean overlap(IpRules.Cidr a, IpRules.Cidr b) {
        long aStart = a.network() & 0xFFFFFFFFL;
        long aEnd = aStart + (1L << (32 - a.prefix())) - 1;
        long bStart = b.network() & 0xFFFFFFFFL;
        long bEnd = bStart + (1L << (32 - b.prefix())) - 1;
        return aStart <= bEnd && bStart <= aEnd;
    }

    private static String cidrLabel(IpRules.Cidr cidr) {
        return IpRules.formatIpv4(cidr.network()) + "/" + cidr.prefix();
    }

    private static void abortSocket(Socket socket) {
        try {
            socket.setSoLinger(true, 0);
        } catch (IOException | RuntimeException ignored) {
        }
        try {
            socket.close();
        } catch (IOException ignored) {
        }
    }

    private static void closeQuietly(Socket socket) {
        try {
            socket.close();
        } catch (IOException ignored) {
        }
    }

    private static void join(Thread thread, long millis) {
        if (thread == null || thread == Thread.currentThread()) {
            return;
        }
        try {
            thread.join(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static String safeMessage(Throwable error) {
        String message = error.getMessage();
        return message == null || message.isBlank() ? error.getClass().getSimpleName() : message;
    }

    /** 默认查找 WinDivert 文件：系统属性/环境变量优先；其次应用旁、项目打包目录。 */
    public static Path defaultWindivertDirectory() throws IOException {
        String property = System.getProperty("shadowrelay.windivert.dir");
        if (property != null && !property.isBlank()) {
            return validateDir(Path.of(property));
        }
        String env = System.getenv("SHADOWRELAY_WINDIVERT_DIR");
        if (env != null && !env.isBlank()) {
            return validateDir(Path.of(env));
        }
        List<Path> candidates = new ArrayList<>();
        try {
            Path code = Path.of(WindowsTransparentProxy.class.getProtectionDomain()
                    .getCodeSource().getLocation().toURI()).toAbsolutePath().normalize();
            Path dir = Files.isDirectory(code) ? code : code.getParent();
            for (int i = 0; i < 3 && dir != null; i++) {
                candidates.add(dir.resolve("windivert"));
                dir = dir.getParent();
            }
        } catch (Exception ignored) {
        }
        candidates.add(Path.of("packaging", "windows", "windivert").toAbsolutePath().normalize());
        candidates.add(Path.of("windivert").toAbsolutePath().normalize());
        for (Path candidate : candidates) {
            try {
                return validateDir(candidate);
            } catch (IOException ignored) {
            }
        }
        throw new IOException("未找到 WinDivert.dll / WinDivert64.sys。请把 windivert 文件夹放在应用目录旁，"
                + "或设置环境变量 SHADOWRELAY_WINDIVERT_DIR 指向包含这两个文件的目录");
    }

    private static Path validateDir(Path dir) throws IOException {
        Path absolute = dir.toAbsolutePath().normalize();
        if (!Files.isRegularFile(absolute.resolve("WinDivert.dll"))
                || !Files.isRegularFile(absolute.resolve("WinDivert64.sys"))) {
            throw new IOException("目录 " + absolute + " 缺少 WinDivert.dll 或 WinDivert64.sys");
        }
        return absolute;
    }

    // ------------------------------------------------------------ data

    private record FlowKey(int srcIp, int srcPort, int dstIp, int dstPort) {
        @Override
        public String toString() {
            return IpRules.formatIpv4(srcIp) + ":" + srcPort + " -> " + IpRules.formatIpv4(dstIp) + ":" + dstPort;
        }
    }

    private record RelayKey(int remoteIp, int remotePort) {
    }

    private static final class NatEntry {
        final FlowKey key;
        final RelayKey relayKey;
        final int initialSeq;
        volatile long lastActivityNanos;
        volatile boolean appFinSeen;
        volatile boolean relayFinSeen;
        volatile boolean retired;
        volatile long closeDeadlineNanos;
        final AtomicReference<Socket> relaySocket = new AtomicReference<>();

        NatEntry(FlowKey key, RelayKey relayKey, int initialSeq, long nowNanos) {
            this.key = key;
            this.relayKey = relayKey;
            this.initialSeq = initialSeq;
            this.lastActivityNanos = nowNanos;
        }
    }

    private static final class Capture {
        final IpRules.Cidr cidr;
        final WinDivertNative nativeHandle;
        final String filter;
        volatile Thread thread;

        Capture(IpRules.Cidr cidr, WinDivertNative nativeHandle, String filter) {
            this.cidr = cidr;
            this.nativeHandle = nativeHandle;
            this.filter = filter;
        }
    }

    private static final class RuleSet {
        private final List<IpRules.Cidr> cidrs;
        private final Set<Integer> ports;
        private final List<String> cidrText;

        private RuleSet(List<IpRules.Cidr> cidrs, Set<Integer> ports, List<String> cidrText) {
            this.cidrs = cidrs;
            this.ports = ports;
            this.cidrText = cidrText;
        }

        static RuleSet from(ClientConfig config) {
            List<IpRules.Cidr> cidrs = new ArrayList<>();
            List<String> text = new ArrayList<>();
            if (config.transparent != null && config.transparent.ipCidrs != null) {
                for (String cidr : config.transparent.ipCidrs) {
                    cidrs.add(IpRules.parseCidr(cidr));
                    text.add(IpRules.normalizeCidr(cidr));
                }
            }
            return new RuleSet(List.copyOf(cidrs), Set.copyOf(config.rules.ports), List.copyOf(text));
        }

        boolean matches(int ipv4, int port) {
            if (!ports.contains(port) || !IpRules.isPublicIpv4(ipv4)) {
                return false;
            }
            for (IpRules.Cidr cidr : cidrs) {
                if (cidr.matches(ipv4)) {
                    return true;
                }
            }
            return false;
        }

        List<String> logged() {
            return cidrText;
        }

        List<IpRules.Cidr> cidrs() {
            return cidrs;
        }

        Set<Integer> ports() {
            return ports;
        }
    }
}
