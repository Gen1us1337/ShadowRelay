package org.shadowrelay.platform.windows;

import java.io.IOException;
import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.SymbolLookup;
import java.lang.foreign.ValueLayout;
import java.lang.invoke.MethodHandle;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * WinDivert 2.2.x 的最小 JDK FFM 绑定（x64）。
 * 只封装 WinDivertOpen/Recv/Send/HelperCalcChecksums/Shutdown/Close。
 * 包内私有：生命周期由 WindowsTransparentProxy 管理。
 */
final class WinDivertNative {
    static final int ADDRESS_SIZE = 80;
    static final int MAX_PACKET_SIZE = 65_535;
    private static final int LAYER_NETWORK = 0;
    private static final int SHUTDOWN_BOTH = 3;

    private Arena arena;
    private MemorySegment handle;
    private MemorySegment packetBuf;
    private MemorySegment addressBuf;
    private MemorySegment recvLen;
    private MemorySegment sendLen;
    private MethodHandle recv;
    private MethodHandle send;
    private MethodHandle calcChecksums;
    private MethodHandle shutdown;
    private MethodHandle close;
    private MethodHandle getLastError;
    private boolean disposed;
    private boolean shutdownRequested;

    WinDivertNative(Path windivertDir, String filter) throws IOException {
        Path dll = windivertDir.resolve("WinDivert.dll").toAbsolutePath().normalize();
        Path sys = windivertDir.resolve("WinDivert64.sys").toAbsolutePath().normalize();
        if (!Files.isRegularFile(dll) || !Files.isRegularFile(sys)) {
            throw new IOException("未找到 WinDivert.dll 或 WinDivert64.sys（目录：" + windivertDir
                    + "）。请确认已将 WinDivert 2.2.x 的 x64 DLL 和驱动放在一起");
        }
        Arena localArena = Arena.ofShared();
        try {
            Linker linker = Linker.nativeLinker();
            SymbolLookup lib = SymbolLookup.libraryLookup(dll.toString(), localArena);
            MethodHandle open = linker.downcallHandle(
                    lib.find("WinDivertOpen").orElseThrow(() -> new IOException("WinDivert.dll 缺少 WinDivertOpen")),
                    FunctionDescriptor.of(ValueLayout.ADDRESS, ValueLayout.ADDRESS, ValueLayout.JAVA_INT,
                            ValueLayout.JAVA_SHORT, ValueLayout.JAVA_LONG));
            recv = linker.downcallHandle(
                    lib.find("WinDivertRecv").orElseThrow(() -> new IOException("WinDivert.dll 缺少 WinDivertRecv")),
                    FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS, ValueLayout.ADDRESS,
                            ValueLayout.JAVA_INT, ValueLayout.ADDRESS, ValueLayout.ADDRESS));
            send = linker.downcallHandle(
                    lib.find("WinDivertSend").orElseThrow(() -> new IOException("WinDivert.dll 缺少 WinDivertSend")),
                    FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS, ValueLayout.ADDRESS,
                            ValueLayout.JAVA_INT, ValueLayout.ADDRESS, ValueLayout.ADDRESS));
            calcChecksums = linker.downcallHandle(
                    lib.find("WinDivertHelperCalcChecksums").orElseThrow(
                            () -> new IOException("WinDivert.dll 缺少 WinDivertHelperCalcChecksums")),
                    FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS, ValueLayout.JAVA_INT,
                            ValueLayout.ADDRESS, ValueLayout.JAVA_LONG));
            shutdown = linker.downcallHandle(
                    lib.find("WinDivertShutdown").orElseThrow(() -> new IOException("WinDivert.dll 缺少 WinDivertShutdown")),
                    FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS, ValueLayout.JAVA_INT));
            close = linker.downcallHandle(
                    lib.find("WinDivertClose").orElseThrow(() -> new IOException("WinDivert.dll 缺少 WinDivertClose")),
                    FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS));
            try {
                SymbolLookup kernel32 = SymbolLookup.libraryLookup("kernel32", localArena);
                getLastError = linker.downcallHandle(
                        kernel32.find("GetLastError").orElseThrow(() -> new IOException("kernel32 缺少 GetLastError")),
                        FunctionDescriptor.of(ValueLayout.JAVA_INT));
            } catch (Throwable ignored) {
                getLastError = null;
            }
            MemorySegment filterSegment = cString(localArena, filter);
            MemorySegment rawHandle = (MemorySegment) open.invokeExact(filterSegment, LAYER_NETWORK,
                    (short) 0, 0L);
            if (rawHandle == null || rawHandle.address() == 0L || rawHandle.address() == -1L) {
                int error = lastError();
                throw new IOException("WinDivertOpen 失败（错误码 " + error + "）。"
                        + hint(error) + "。请确认以管理员身份运行，并且 WinDivert.dll 与 WinDivert64.sys 位于 "
                        + windivertDir);
            }
            packetBuf = localArena.allocate(MAX_PACKET_SIZE);
            addressBuf = localArena.allocate(ADDRESS_SIZE);
            recvLen = localArena.allocate(ValueLayout.JAVA_INT);
            sendLen = localArena.allocate(ValueLayout.JAVA_INT);
            this.arena = localArena;
            this.handle = rawHandle;
        } catch (IOException e) {
            closeArenaQuietly(localArena);
            throw e;
        } catch (Throwable t) {
            closeArenaQuietly(localArena);
            throw new IOException("加载 WinDivert 失败：" + t.getMessage(), t);
        }
    }

    private static String hint(int error) {
        return switch (error) {
            case 5 -> "访问被拒绝，透明 IP 模式需要管理员权限";
            case 2, 3, 126, 127 -> "驱动或 DLL 文件缺失/无法加载";
            case 577 -> "驱动签名或加载策略被系统拒绝";
            default -> "请检查管理员权限、驱动安装策略与 WinDivert 文件完整性";
        };
    }

    private static MemorySegment cString(Arena arena, String text) {
        byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
        MemorySegment segment = arena.allocate(bytes.length + 1L, 1);
        MemorySegment.copy(bytes, 0, segment, ValueLayout.JAVA_BYTE, 0, bytes.length);
        segment.set(ValueLayout.JAVA_BYTE, bytes.length, (byte) 0);
        return segment;
    }

    private int lastError() {
        if (getLastError == null) {
            return -1;
        }
        try {
            return (int) getLastError.invokeExact();
        } catch (Throwable t) {
            return -1;
        }
    }

    /** 阻塞接收一个包。返回包长；失败返回 -1（并可在 lastReceiveError 查看错误码，-1 未知）。 */
    int receive(byte[] packet, byte[] address) throws IOException {
        if (disposed) {
            return -1;
        }
        try {
            int ok = (int) recv.invokeExact(handle, packetBuf, MAX_PACKET_SIZE, recvLen, addressBuf);
            if (ok == 0) {
                lastReceiveError = lastError();
                return -1;
            }
            int length = recvLen.get(ValueLayout.JAVA_INT, 0);
            if (length <= 0 || length > packet.length || length > MAX_PACKET_SIZE) {
                lastReceiveError = -2;
                return -1;
            }
            MemorySegment.copy(packetBuf, ValueLayout.JAVA_BYTE, 0, packet, 0, length);
            MemorySegment.copy(addressBuf, ValueLayout.JAVA_BYTE, 0, address, 0, ADDRESS_SIZE);
            lastReceiveError = 0;
            return length;
        } catch (Throwable t) {
            throw new IOException("WinDivertRecv 调用失败：" + t.getMessage(), t);
        }
    }

    private int lastReceiveError = -1;
    private volatile int lastSendError = -1;

    int lastReceiveError() {
        return lastReceiveError;
    }

    int lastSendError() {
        return lastSendError;
    }

    /** 重新计算 IPv4/TCP 校验和并回写 address 的 checksum 标志位。 */
    boolean calculateChecksums(byte[] packet, int length, byte[] address) throws IOException {
        try {
            MemorySegment.copy(packet, 0, packetBuf, ValueLayout.JAVA_BYTE, 0, length);
            MemorySegment.copy(address, 0, addressBuf, ValueLayout.JAVA_BYTE, 0, ADDRESS_SIZE);
            int ok = (int) calcChecksums.invokeExact(packetBuf, length, addressBuf, 0L);
            MemorySegment.copy(addressBuf, ValueLayout.JAVA_BYTE, 0, address, 0, ADDRESS_SIZE);
            return ok != 0;
        } catch (Throwable t) {
            throw new IOException("WinDivertHelperCalcChecksums 调用失败：" + t.getMessage(), t);
        }
    }

    /** 发送（或回注）一个包；address 中的 Outbound 位决定方向。 */
    boolean sendPacket(byte[] packet, int length, byte[] address) throws IOException {
        try {
            MemorySegment.copy(packet, 0, packetBuf, ValueLayout.JAVA_BYTE, 0, length);
            MemorySegment.copy(address, 0, addressBuf, ValueLayout.JAVA_BYTE, 0, ADDRESS_SIZE);
            int ok = (int) send.invokeExact(handle, packetBuf, length, sendLen, addressBuf);
            if (ok == 0) {
                lastSendError = lastError();
                return false;
            }
            lastSendError = 0;
            return true;
        } catch (Throwable t) {
            throw new IOException("WinDivertSend 调用失败：" + t.getMessage(), t);
        }
    }

    /** 从其他线程解除阻塞的 recv；可重复调用。 */
    synchronized void signalShutdown() {
        if (shutdownRequested || disposed || handle == null) {
            return;
        }
        shutdownRequested = true;
        try {
            int ok = (int) shutdown.invokeExact(handle, SHUTDOWN_BOTH);
            if (ok == 0 && lastError() == 0) {
                // 失败通常只是句柄已经被关闭；调用线程马上会退出 recv 循环。
            }
        } catch (Throwable ignored) {
        }
    }

    boolean isShutdownRequested() {
        return shutdownRequested;
    }

    void dispose() {
        if (disposed) {
            return;
        }
        disposed = true;
        try {
            if (handle != null && !shutdownRequested) {
                signalShutdown();
            }
            if (handle != null) {
                close.invokeExact(handle);
            }
        } catch (Throwable ignored) {
        }
        if (arena != null) {
            try {
                arena.close();
            } catch (Throwable ignored) {
            }
            arena = null;
        }
        handle = null;
    }

    private static void closeArenaQuietly(Arena arena) {
        try {
            arena.close();
        } catch (Throwable ignored) {
        }
    }
}
