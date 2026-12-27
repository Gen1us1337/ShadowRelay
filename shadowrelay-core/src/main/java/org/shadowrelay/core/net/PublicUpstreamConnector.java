package org.shadowrelay.core.net;

import java.io.IOException;
import java.net.ConnectException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.shadowrelay.protocol.RelayStatus;

/**
 * 生产出口：服务端 DNS 解析 → 全部地址必须为公网单播 → 按解析结果建立 TCP。
 * DNS 解析设置了总超时，连接多个地址时共享同一个总超时预算。
 */
public final class PublicUpstreamConnector implements UpstreamConnector {
    private final ExecutorService resolver = Executors.newVirtualThreadPerTaskExecutor();

    @Override
    public Socket connect(String domain, int port, int connectTimeoutMs) throws IOException {
        Future<InetAddress[]> future = resolver.submit(() -> {
            if ("public".equalsIgnoreCase(System.getProperty("shadowrelay.dns.mode", ""))) {
                return new InetAddress[]{DirectDnsResolver.resolve(domain, connectTimeoutMs)};
            }
            return InetAddress.getAllByName(domain);
        });
        InetAddress[] addresses;
        try {
            addresses = future.get(connectTimeoutMs, TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            future.cancel(true);
            throw new UpstreamException(RelayStatus.DNS_FAILED, "域名解析超时");
        } catch (ExecutionException e) {
            throw new UpstreamException(RelayStatus.DNS_FAILED, "域名解析失败", e.getCause());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new UpstreamException(RelayStatus.INTERNAL_ERROR, "域名解析被中断", e);
        }
        if (addresses == null || addresses.length == 0) {
            throw new UpstreamException(RelayStatus.DNS_FAILED, "域名没有解析结果");
        }
        for (InetAddress address : addresses) {
            if (!TargetPolicy.isPublicAddress(address)) {
                throw new UpstreamException(RelayStatus.FORBIDDEN_TARGET,
                        "目标解析到非公网地址，已拒绝连接");
            }
        }
        long deadlineNanos = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(connectTimeoutMs);
        IOException last = null;
        for (InetAddress address : addresses) {
            long remainingMs = TimeUnit.NANOSECONDS.toMillis(deadlineNanos - System.nanoTime());
            if (remainingMs <= 0) {
                break;
            }
            Socket socket = new Socket();
            try {
                socket.setTcpNoDelay(true);
                socket.connect(new InetSocketAddress(address, port), (int) Math.min(remainingMs, Integer.MAX_VALUE));
                return socket;
            } catch (SocketTimeoutException e) {
                closeQuietly(socket);
                last = new UpstreamException(RelayStatus.CONNECT_TIMEOUT, "连接目标超时", e);
            } catch (ConnectException e) {
                closeQuietly(socket);
                last = new UpstreamException(RelayStatus.CONNECT_REFUSED, "目标拒绝连接", e);
            } catch (IOException e) {
                closeQuietly(socket);
                last = new UpstreamException(RelayStatus.CONNECT_FAILED, "连接目标失败", e);
            }
        }
        if (last != null) {
            throw last;
        }
        throw new UpstreamException(RelayStatus.CONNECT_TIMEOUT, "连接目标超时");
    }

    private static void closeQuietly(Socket socket) {
        try {
            socket.close();
        } catch (IOException ignored) {
        }
    }

    @Override
    public void close() {
        resolver.shutdownNow();
    }
}
