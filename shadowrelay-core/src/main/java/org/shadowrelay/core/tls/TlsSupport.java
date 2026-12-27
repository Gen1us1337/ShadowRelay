package org.shadowrelay.core.tls;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.security.SecureRandom;
import java.security.cert.CertificateException;
import java.security.cert.X509Certificate;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLServerSocket;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;
import org.shadowrelay.core.config.Hashes;
import org.shadowrelay.core.net.DirectDnsResolver;

/** JDK 自带 TLS 1.3。服务器身份通过配置里的证书 SHA-256 指纹固定，不依赖系统信任库。 */
public final class TlsSupport {
    public static final String TLS13 = "TLSv1.3";
    private static final String[] PROTOCOLS = {TLS13};

    private TlsSupport() {
    }

    public static SSLContext createServerContext(Path certFile, Path keyFile)
            throws IOException, GeneralSecurityException {
        CertTools.KeyMaterial material = CertTools.load(certFile, keyFile);
        // 仅用于内存中 KeyStore 的临时口令；随机生成、不写入磁盘。
        byte[] random = new byte[24];
        new SecureRandom().nextBytes(random);
        char[] storePassword = java.util.Base64.getUrlEncoder().withoutPadding()
                .encodeToString(random).toCharArray();
        KeyStore keyStore = KeyStore.getInstance("PKCS12");
        keyStore.load(null, null);
        keyStore.setKeyEntry("shadowrelay-server", material.privateKey(), storePassword,
                new java.security.cert.Certificate[]{material.certificate()});
        KeyManagerFactory kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        kmf.init(keyStore, storePassword);
        SSLContext context = SSLContext.getInstance("TLS");
        context.init(kmf.getKeyManagers(), null, new SecureRandom());
        return context;
    }

    /** 仅校验固定指纹和有效期；证书是自签名的，不校验证书链与主机名。 */
    public static SSLContext createPinnedClientContext(String expectedFingerprint)
            throws GeneralSecurityException {
        String expected = Hashes.normalizeFingerprint(expectedFingerprint);
        SSLContext context = SSLContext.getInstance("TLS");
        context.init(null, new TrustManager[]{new PinnedTrustManager(expected)}, new SecureRandom());
        return context;
    }

    private static final class PinnedTrustManager implements X509TrustManager {
        private final String expected;

        PinnedTrustManager(String expected) {
            this.expected = expected;
        }

        @Override
        public void checkClientTrusted(X509Certificate[] chain, String authType) throws CertificateException {
            throw new CertificateException("客户端模式不会校验客户端证书");
        }

        @Override
        public void checkServerTrusted(X509Certificate[] chain, String authType) throws CertificateException {
            if (chain == null || chain.length == 0) {
                throw new CertificateException("服务器未提供证书");
            }
            chain[0].checkValidity();
            String actual;
            try {
                actual = Hashes.sha256Hex(chain[0].getEncoded());
            } catch (java.security.cert.CertificateEncodingException e) {
                throw new CertificateException("无法计算服务器证书指纹", e);
            }
            if (!Hashes.constantTimeEquals(actual, expected)) {
                throw new CertificateException("服务器证书指纹不匹配：请确认服务器证书未被更换，或连接是否被劫持");
            }
        }

        @Override
        public X509Certificate[] getAcceptedIssuers() {
            return new X509Certificate[0];
        }
    }

    public static SSLServerSocket createServerSocket(SSLContext context, String host, int port)
            throws IOException {
        SSLServerSocket socket = (SSLServerSocket) context.getServerSocketFactory().createServerSocket();
        socket.setReuseAddress(true);
        socket.bind(new InetSocketAddress(host, port), 128);
        socket.setEnabledProtocols(PROTOCOLS);
        socket.setNeedClientAuth(false);
        return socket;
    }

    public static SSLSocket dial(String host, int port, String pin, int connectMs) throws IOException {
        SSLContext context;
        try {
            context = createPinnedClientContext(pin);
        } catch (GeneralSecurityException | IllegalArgumentException e) {
            throw new IOException("TLS 配置无效: " + e.getMessage(), e);
        }
        SSLSocket socket = (SSLSocket) context.getSocketFactory().createSocket();
        try {
            socket.setSoTimeout(connectMs);
            InetSocketAddress target;
            String normalized = host == null ? "" : host.trim();
            if (normalized.matches("\\d{1,3}(\\.\\d{1,3}){3}") || normalized.equalsIgnoreCase("localhost")) {
                target = new InetSocketAddress(normalized, port);
            } else {
                // 服务器地址可能是域名；Wintun 的 FakeIP DNS 生效时不能让 Java 走系统解析器，
                // 否则会把服务器域名解析成 198.18.x。先走直连 DNS，失败再退回系统解析。
                InetAddress resolved;
                try {
                    resolved = DirectDnsResolver.resolve(normalized, connectMs);
                } catch (IOException dnsError) {
                    resolved = InetAddress.getByName(normalized);
                }
                target = new InetSocketAddress(resolved, port);
            }
            socket.connect(target, connectMs);
            SSLParameters parameters = socket.getSSLParameters();
            parameters.setProtocols(PROTOCOLS);
            socket.setSSLParameters(parameters);
            socket.setTcpNoDelay(true);
            socket.startHandshake();
            return socket;
        } catch (IOException | RuntimeException e) {
            try {
                socket.close();
            } catch (IOException ignored) {
            }
            throw e;
        }
    }
}
