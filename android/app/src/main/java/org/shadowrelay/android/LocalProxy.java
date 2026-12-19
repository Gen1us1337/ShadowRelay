package org.shadowrelay.android;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketException;
import java.nio.charset.StandardCharsets;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 本地 HTTP 代理：监听 127.0.0.1:17890。
 * 规则命中的域名走 ShadowRelay TLS 隧道；未命中的域名在手机本地直接连接（方案 A）。
 */
final class LocalProxy {
    static final int PORT = 17890;
    private final RelayApp app;
    private ServerSocket server;
    private Thread acceptThread;
    private volatile boolean running;
    private final Set<Socket> sockets = ConcurrentHashMap.newKeySet();

    LocalProxy(RelayApp app) {
        this.app = app;
    }

    synchronized void start() throws IOException {
        if (running) {
            return;
        }
        ServerSocket ss = new ServerSocket();
        ss.setReuseAddress(true);
        ss.bind(new InetSocketAddress("127.0.0.1", PORT), 128);
        server = ss;
        running = true;
        acceptThread = new Thread(this::acceptLoop, "sr-proxy-accept");
        acceptThread.start();
        app.log("本地 HTTP 代理已启动：127.0.0.1:" + PORT);
    }

    synchronized void stop() {
        if (!running && server == null) {
            return;
        }
        running = false;
        if (server != null) {
            try {
                server.close();
            } catch (IOException ignored) {
            }
            server = null;
        }
        for (Socket s : sockets) {
            closeQuietly(s);
        }
        sockets.clear();
        app.log("本地 HTTP 代理已停止");
    }

    private void acceptLoop() {
        while (running) {
            try {
                Socket client = server.accept();
                sockets.add(client);
                Thread worker = new Thread(() -> handle(client), "sr-proxy-client");
                worker.start();
            } catch (IOException e) {
                if (running) {
                    app.log("本地代理 accept 失败：" + e.getMessage());
                }
                break;
            }
        }
    }

    private void handle(Socket client) {
        app.statsConnectionOpened();
        OutputStream clientOut = null;
        boolean responded = false;
        try {
            client.setTcpNoDelay(true);
            client.setSoTimeout(30000);
            InputStream clientIn = client.getInputStream();
            clientOut = client.getOutputStream();
            byte[] header = readHeader(clientIn);
            if (header == null) {
                return;
            }
            String text = new String(header, StandardCharsets.ISO_8859_1);
            String[] lines = text.split("\r?\n", -1);
            if (lines.length == 0) {
                sendError(clientOut, 400, "Bad Request", "请求为空");
                return;
            }
            String[] req = lines[0].trim().split(" +", 3);
            if (req.length != 3) {
                sendError(clientOut, 400, "Bad Request", "请求行格式错误");
                return;
            }
            String method = req[0];
            String target = req[1];
            String version = req[2];
            RelayConfig cfg = app.config();
            if ("CONNECT".equalsIgnoreCase(method)) {
                String[] authority = parseAuthority(target, true);
                String host = authority[0];
                int port = Integer.parseInt(authority[1]);
                boolean matched = isAllowed(cfg, host, port);
                Remote remote;
                if (matched) {
                    app.log("已放行（隧道）：" + host + ":" + port);
                    remote = RelayClient.openTunnel(cfg, host, port);
                } else {
                    app.log("直连：" + host + ":" + port);
                    remote = connectDirect(host, port);
                }
                clientOut.write(("HTTP/1.1 200 Connection Established\r\n"
                        + "Proxy-Agent: ShadowRelay-Android\r\n\r\n").getBytes(StandardCharsets.ISO_8859_1));
                clientOut.flush();
                responded = true;
                client.setSoTimeout(0);
                relay(client, clientIn, clientOut, remote);
            } else {
                if (!target.regionMatches(true, 0, "http://", 0, 7)) {
                    sendError(clientOut, 400, "Bad Request", "普通 HTTP 代理请求只支持 http:// 绝对地址");
                    return;
                }
                String rest = target.substring(7);
                int slash = rest.indexOf('/');
                int qmark = rest.indexOf('?');
                int cut;
                if (slash < 0) {
                    cut = qmark;
                } else if (qmark < 0) {
                    cut = slash;
                } else {
                    cut = Math.min(slash, qmark);
                }
                String authorityText = cut >= 0 ? rest.substring(0, cut) : rest;
                String path;
                if (cut < 0) {
                    path = "/";
                } else if (rest.charAt(cut) == '/') {
                    path = rest.substring(cut);
                } else {
                    path = "/" + rest.substring(cut);
                }
                String[] authority = parseAuthority(authorityText, false);
                String host = authority[0];
                int port = Integer.parseInt(authority[1]);
                boolean matched = isAllowed(cfg, host, port);
                Remote remote;
                if (matched) {
                    app.log("已放行 HTTP（隧道）：" + host + ":" + port);
                    remote = RelayClient.openTunnel(cfg, host, port);
                } else {
                    app.log("直连 HTTP：" + host + ":" + port);
                    remote = connectDirect(host, port);
                }
                StringBuilder out = new StringBuilder();
                out.append(method).append(' ').append(path).append(' ').append(version).append("\r\n");
                for (int i = 1; i < lines.length; i++) {
                    String line = lines[i];
                    if (line.isEmpty()) {
                        break;
                    }
                    String lower = line.toLowerCase(java.util.Locale.ROOT);
                    if (lower.startsWith("proxy-connection:") || lower.startsWith("proxy-authorization:")
                            || lower.startsWith("connection:") || lower.startsWith("keep-alive:")) {
                        continue;
                    }
                    out.append(line).append("\r\n");
                }
                out.append("Connection: close\r\n\r\n");
                byte[] request = out.toString().getBytes(StandardCharsets.ISO_8859_1);
                remote.write(request, 0, request.length);
                app.addUp(request.length);
                responded = true;
                client.setSoTimeout(0);
                relay(client, clientIn, clientOut, remote);
            }
        } catch (RelayClient.RelayException e) {
            app.log("隧道返回错误：status=" + e.status + " " + e.getMessage());
            if (!responded) {
                sendErrorQuietly(clientOut, 502, "Bad Gateway", e.getMessage());
            }
        } catch (IllegalArgumentException e) {
            if (!responded) {
                sendErrorQuietly(clientOut, 400, "Bad Request", e.getMessage());
            }
        } catch (IOException e) {
            if (!responded) {
                sendErrorQuietly(clientOut, 502, "Bad Gateway", "连接失败：" + e.getMessage());
            }
        } catch (RuntimeException e) {
            app.log("本地代理内部错误：" + e);
            if (!responded) {
                sendErrorQuietly(clientOut, 500, "Internal Server Error", "代理内部错误");
            }
        } finally {
            sockets.remove(client);
            closeQuietly(client);
            app.statsConnectionClosed();
        }
    }

    private void relay(Socket client, InputStream clientIn, OutputStream clientOut, Remote remote) {
        Thread up = new Thread(() -> {
            byte[] buffer = new byte[16384];
            try {
                int n;
                while ((n = clientIn.read(buffer)) != -1) {
                    remote.write(buffer, 0, n);
                    app.addUp(n);
                }
                try {
                    remote.shutdownOutput();
                } catch (IOException ignored) {
                }
            } catch (IOException e) {
                closeQuietly(remote);
                closeQuietly(client);
            }
        }, "sr-relay-up");
        up.start();
        try {
            byte[] buffer = new byte[16384];
            int n;
            while ((n = remote.read(buffer, 0, buffer.length)) != -1) {
                clientOut.write(buffer, 0, n);
                clientOut.flush();
                app.addDown(n);
            }
            try {
                client.shutdownOutput();
            } catch (IOException ignored) {
            }
        } catch (IOException ignored) {
        } finally {
            closeQuietly(remote);
            try {
                up.join(2500);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
    }

    private static Remote connectDirect(String host, int port) throws IOException {
        Socket socket = new Socket();
        socket.connect(new InetSocketAddress(host, port), 15000);
        socket.setSoTimeout(300000);
        socket.setTcpNoDelay(true);
        return new SocketRemote(socket);
    }

    private static boolean isAllowed(RelayConfig cfg, String host, int port) {
        if (!cfg.ports.contains(port)) {
            return false;
        }
        for (String rule : cfg.domains) {
            if (host.equals(rule) || host.endsWith("." + rule)) {
                return true;
            }
        }
        return false;
    }

    private static String[] parseAuthority(String target, boolean requirePort) {
        String host;
        String portText;
        if (target.startsWith("[")) {
            throw new IllegalArgumentException("暂不支持 IPv6 字面量目标");
        }
        int colon = target.lastIndexOf(':');
        if (colon > 0) {
            host = target.substring(0, colon);
            portText = target.substring(colon + 1);
        } else {
            if (requirePort) {
                throw new IllegalArgumentException("目标缺少端口");
            }
            host = target;
            portText = "80";
        }
        host = host.trim().toLowerCase(java.util.Locale.ROOT);
        while (host.endsWith(".")) {
            host = host.substring(0, host.length() - 1);
        }
        if (host.isEmpty() || host.contains("/") || host.contains(" ") || host.contains("@")) {
            throw new IllegalArgumentException("目标主机非法");
        }
        int port;
        try {
            port = Integer.parseInt(portText.trim());
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("端口非法");
        }
        if (port < 1 || port > 65535) {
            throw new IllegalArgumentException("端口必须在 1–65535 之间");
        }
        return new String[]{host, String.valueOf(port)};
    }

    private static byte[] readHeader(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream(512);
        int b;
        int matched = 0;
        while ((b = in.read()) != -1) {
            out.write(b);
            if (out.size() > 32768) {
                throw new IOException("请求头过大");
            }
            if ((matched == 0 || matched == 2) && b == '\r') {
                matched++;
            } else if ((matched == 1 || matched == 3) && b == '\n') {
                matched++;
                if (matched == 4) {
                    return out.toByteArray();
                }
            } else if (matched == 0 && b == '\n') {
                return out.toByteArray();
            } else if (matched == 2 && b == '\n') {
                return out.toByteArray();
            } else if (b == '\r') {
                matched = 1;
            } else {
                matched = 0;
            }
        }
        return out.size() == 0 ? null : out.toByteArray();
    }

    private static void sendError(OutputStream out, int code, String reason, String message) throws IOException {
        byte[] body = (message == null ? reason : message).getBytes(StandardCharsets.UTF_8);
        String head = "HTTP/1.1 " + code + " " + reason + "\r\n"
                + "Content-Type: text/plain; charset=utf-8\r\n"
                + "Content-Length: " + body.length + "\r\n"
                + "Connection: close\r\n\r\n";
        out.write(head.getBytes(StandardCharsets.ISO_8859_1));
        out.write(body);
        out.flush();
    }

    private static void sendErrorQuietly(OutputStream out, int code, String reason, String message) {
        if (out == null) {
            return;
        }
        try {
            sendError(out, code, reason, message);
        } catch (IOException ignored) {
        }
    }

    private static void closeQuietly(Socket socket) {
        if (socket != null) {
            try {
                socket.close();
            } catch (IOException ignored) {
            }
        }
    }

    private static void closeQuietly(Remote remote) {
        if (remote != null) {
            try {
                remote.close();
            } catch (IOException ignored) {
            }
        }
    }

    private static final class SocketRemote implements Remote {
        private final Socket socket;
        private final InputStream in;
        private final OutputStream out;

        SocketRemote(Socket socket) throws IOException {
            this.socket = socket;
            this.in = socket.getInputStream();
            this.out = socket.getOutputStream();
        }

        @Override
        public int read(byte[] buffer, int offset, int max) throws IOException {
            return in.read(buffer, offset, max);
        }

        @Override
        public void write(byte[] buffer, int offset, int length) throws IOException {
            out.write(buffer, offset, length);
            out.flush();
        }

        @Override
        public void shutdownOutput() throws IOException {
            socket.shutdownOutput();
        }

        @Override
        public void close() throws IOException {
            socket.close();
        }
    }
}
