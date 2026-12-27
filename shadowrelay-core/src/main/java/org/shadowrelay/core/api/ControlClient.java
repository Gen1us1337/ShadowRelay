package org.shadowrelay.core.api;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.net.SocketTimeoutException;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import javax.net.ssl.SSLSocket;
import org.shadowrelay.core.config.ClientConfig;
import org.shadowrelay.core.log.Log;
import org.shadowrelay.core.tls.TlsSupport;
import org.shadowrelay.protocol.Frame;
import org.shadowrelay.protocol.FrameIO;
import org.shadowrelay.protocol.Protocol;
import org.shadowrelay.protocol.ProtocolException;

/**
 * 服务器控制 API 的长连接客户端。
 *
 * <p>一条 TLS 连接上复用所有控制请求（PING、规则读取/增删、配置读取、通道列表），
 * 读线程把响应按请求 id 匹配给等待中的调用者，同时把服务器主动推送的
 * {@code rules.changed} 等事件异步交给监听器。所有 API 帧均为
 * {@link ApiMessages} 定义的 JSON 信封。</p>
 *
 * <p>与 {@code TunnelClient} 的区别：TunnelClient 为每个代理连接开一条 TLS；
 * ControlClient 是整个客户端生命周期内唯一、持久、带事件推送的控制连接。</p>
 */
public final class ControlClient implements AutoCloseable {
    private final String host;
    private final int port;
    private final String pin;
    private final int connectMs;
    private final int frameBytes;
    private final String token;
    private final String clientId;
    private final Object connectLock = new Object();
    private final AtomicLong nextId = new AtomicLong(1);
    private final AtomicBoolean closed = new AtomicBoolean();
    private final Map<Long, CompletableFuture<ApiMessages.ApiResponse>> pending = new ConcurrentHashMap<>();
    private final List<Consumer<ApiMessages.ApiEvent>> listeners = new CopyOnWriteArrayList<>();
    private volatile SSLSocket socket;
    private volatile DataInputStream in;
    private volatile DataOutputStream out;
    private volatile Thread reader;
    private volatile IOException lastError;

    public ControlClient(ClientConfig config, String token) {
        this(config, token, ApiMessages.DEFAULT_CLIENT_ID);
    }

    public ControlClient(ClientConfig config, String token, String clientId) {
        this.host = config.server.host;
        this.port = config.server.port;
        this.pin = config.server.tlsCertSha256;
        this.connectMs = Math.max(3_000, config.timeouts.connectMs);
        this.frameBytes = config.limits.frameBytes;
        this.token = token == null ? "" : token.trim();
        this.clientId = clientId == null || clientId.isBlank() ? ApiMessages.DEFAULT_CLIENT_ID : clientId.trim();
        if (this.token.isEmpty()) {
            throw new IllegalArgumentException("尚未配置客户端令牌");
        }
    }

    public void addEventListener(Consumer<ApiMessages.ApiEvent> listener) {
        if (listener != null) {
            listeners.add(listener);
        }
    }

    public boolean isConnected() {
        SSLSocket s = socket;
        return s != null && !s.isClosed() && reader != null && reader.isAlive();
    }

    public IOException lastError() {
        return lastError;
    }

    /**
     * 确保 TLS 控制连接已建立并启动读线程。连接失败抛出可读 IOException；
     * 已连接时幂等返回。
     */
    public void connect() throws IOException {
        if (closed.get()) {
            throw new IOException("控制连接已关闭");
        }
        if (isConnected()) {
            return;
        }
        synchronized (connectLock) {
            if (isConnected()) {
                return;
            }
            closeSocketQuietly();
            SSLSocket created;
            try {
                created = TlsSupport.dial(host, port, pin, connectMs);
                created.setSoTimeout(0);
                created.setTcpNoDelay(true);
            } catch (IOException e) {
                lastError = e;
                throw new IOException("无法建立服务器控制连接（" + host + ":" + port + "）："
                        + safeMessage(e), e);
            }
            this.socket = created;
            this.in = new DataInputStream(created.getInputStream());
            this.out = new DataOutputStream(created.getOutputStream());
            this.lastError = null;
            Thread t = Thread.ofVirtual().name("shadowrelay-control-reader").unstarted(this::readLoop);
            this.reader = t;
            t.start();
        }
    }

    /** 发送一个控制请求并等待响应；业务错误以 {@link ControlApiException} 抛出。 */
    public JsonNode call(String op, ObjectNode args) throws IOException {
        ApiMessages.ApiResponse response = request(op, args, false);
        return response.data();
    }

    private ApiMessages.ApiResponse request(String op, ObjectNode args, boolean allowWithoutConnect) throws IOException {
        if (!isConnected()) {
            connect();
        }
        long id = nextId.getAndIncrement();
        CompletableFuture<ApiMessages.ApiResponse> future = new CompletableFuture<>();
        pending.put(id, future);
        ApiMessages.ApiRequest request = new ApiMessages.ApiRequest(id, op, token,
                args == null ? ApiMessages.emptyArgs() : args, clientId);
        try {
            FrameIO.write(out, Protocol.TYPE_API_REQUEST, ApiMessages.encodeRequest(request));
        } catch (IOException e) {
            pending.remove(id);
            closeSocketQuietly();
            throw new IOException("发送 API 请求失败：" + safeMessage(e), e);
        }
        try {
            ApiMessages.ApiResponse response = future.get(connectMs + 2_000L, TimeUnit.MILLISECONDS);
            if (!response.ok()) {
                ApiMessages.ApiError error = response.error();
                throw new ControlApiException(error == null ? "INTERNAL_ERROR" : error.code(),
                        error == null ? "服务器拒绝了请求" : error.message());
            }
            return response;
        } catch (TimeoutException e) {
            pending.remove(id);
            throw new IOException("服务器控制请求超时：" + op);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            pending.remove(id);
            throw new IOException("等待服务器控制响应被中断", e);
        } catch (ExecutionException e) {
            Throwable cause = e.getCause();
            if (cause instanceof IOException io) {
                throw io;
            }
            throw new IOException("服务器控制请求失败：" + safeMessage(cause), cause);
        }
    }

    /** 读取控制连接直到断开；所有未完成请求会失败，不会静默悬挂。 */
    private void readLoop() {
        try {
            while (!closed.get() && isSocketOpen()) {
                Frame frame = FrameIO.read(in, frameBytes);
                if (frame.type() == Protocol.TYPE_API_RESPONSE) {
                    ApiMessages.ApiResponse response = ApiMessages.decodeResponse(frame.payload());
                    CompletableFuture<ApiMessages.ApiResponse> future = pending.remove(response.id());
                    if (future != null) {
                        future.complete(response);
                    }
                } else if (frame.type() == Protocol.TYPE_API_EVENT) {
                    ApiMessages.ApiEvent event = ApiMessages.decodeEvent(frame.payload());
                    for (Consumer<ApiMessages.ApiEvent> listener : listeners) {
                        try {
                            listener.accept(event);
                        } catch (RuntimeException e) {
                            Log.warn("处理服务器事件失败：" + safeMessage(e));
                        }
                    }
                } else {
                    throw new ProtocolException("控制连接收到非法帧类型: " + frame.type());
                }
            }
        } catch (Throwable t) {
            if (!closed.get()) {
                lastError = t instanceof IOException io ? io : new IOException(safeMessage(t), t);
                Log.warn("服务器控制连接已断开：" + safeMessage(t));
            }
        } finally {
            failPending(lastError == null ? new IOException("服务器控制连接已断开") : lastError);
            closeSocketQuietly();
        }
    }

    private void failPending(IOException error) {
        for (Map.Entry<Long, CompletableFuture<ApiMessages.ApiResponse>> entry : pending.entrySet()) {
            CompletableFuture<ApiMessages.ApiResponse> future = pending.remove(entry.getKey());
            if (future != null) {
                future.completeExceptionally(error);
            }
        }
    }

    private boolean isSocketOpen() {
        SSLSocket s = socket;
        return s != null && !s.isClosed();
    }

    private void closeSocketQuietly() {
        SSLSocket s = socket;
        socket = null;
        if (s != null) {
            try {
                s.close();
            } catch (IOException ignored) {
            }
        }
    }

    // ------------------------------------------------------------------
    // 业务辅助：请求/响应 DTO 解码
    // ------------------------------------------------------------------

    public long ping() throws IOException {
        long start = System.nanoTime();
        call("ping", ApiMessages.emptyArgs());
        long micros = (System.nanoTime() - start) / 1_000;
        return Math.max(0, Math.round(micros / 1000.0));
    }

    public ApiMessages.HelloData hello() throws IOException {
        return decode(call("hello", ApiMessages.emptyArgs()), ApiMessages.HelloData.class);
    }

    public ApiMessages.RulesSnapshot rulesList() throws IOException {
        return decode(call("rules.list", ApiMessages.emptyArgs()), ApiMessages.RulesSnapshot.class);
    }

    public ApiMessages.RulesAddResult rulesAdd(String domain) throws IOException {
        ObjectNode args = ApiMessages.mapper().createObjectNode();
        args.put("domain", domain);
        return decode(call("rules.add", args), ApiMessages.RulesAddResult.class);
    }

    public ApiMessages.RulesRemoveResult rulesRemove(String domain) throws IOException {
        ObjectNode args = ApiMessages.mapper().createObjectNode();
        args.put("domain", domain);
        return decode(call("rules.remove", args), ApiMessages.RulesRemoveResult.class);
    }

    public ApiMessages.ConfigData configGet() throws IOException {
        return decode(call("config.get", ApiMessages.emptyArgs()), ApiMessages.ConfigData.class);
    }

    public ApiMessages.ChannelsData channelsList() throws IOException {
        return decode(call("channels.list", ApiMessages.emptyArgs()), ApiMessages.ChannelsData.class);
    }

    public static <T> T decode(JsonNode node, Class<T> type) throws IOException {
        try {
            return ApiMessages.mapper().treeToValue(node, type);
        } catch (Exception e) {
            throw new IOException("解析服务器控制响应失败：" + safeMessage(e), e);
        }
    }

    private static String safeMessage(Throwable error) {
        String message = error.getMessage();
        return message == null || message.isBlank() ? error.getClass().getSimpleName() : message;
    }

    @Override
    public void close() {
        if (!closed.compareAndSet(false, true)) {
            return;
        }
        failPending(new IOException("控制连接已关闭"));
        closeSocketQuietly();
        Thread t = reader;
        if (t != null && t != Thread.currentThread()) {
            try {
                t.join(1_000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
    }
}
