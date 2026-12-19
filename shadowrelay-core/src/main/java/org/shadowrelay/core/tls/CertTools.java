package org.shadowrelay.core.tls;

import java.io.IOException;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.PrivateKey;
import java.security.SecureRandom;
import java.security.Security;
import java.security.spec.ECGenParameterSpec;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.util.Base64;
import java.util.Date;
import org.bouncycastle.asn1.x500.X500Name;
import org.bouncycastle.asn1.x509.BasicConstraints;
import org.bouncycastle.asn1.x509.ExtendedKeyUsage;
import org.bouncycastle.asn1.x509.Extension;
import org.bouncycastle.asn1.x509.KeyPurposeId;
import org.bouncycastle.asn1.x509.KeyUsage;
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter;
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder;
import org.bouncycastle.jce.provider.BouncyCastleProvider;
import org.bouncycastle.operator.ContentSigner;
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder;
import org.shadowrelay.core.config.ConfigStore;
import org.shadowrelay.core.config.FilePermissions;
import org.shadowrelay.core.config.Hashes;

/**
 * 自签 EC P-256 证书的生成、PEM 读写与指纹计算。
 * 私钥为未加密 PKCS#8（依赖文件系统权限保护），仅用于 ShadowRelay 自用 TLS 身份。
 */
public final class CertTools {
    public record KeyMaterial(X509Certificate certificate, PrivateKey privateKey) {
        public String fingerprint() {
            try {
                return Hashes.sha256Hex(certificate.getEncoded());
            } catch (java.security.cert.CertificateEncodingException e) {
                throw new IllegalStateException(e);
            }
        }
    }

    private static final SecureRandom RANDOM = new SecureRandom();

    static {
        if (Security.getProvider(BouncyCastleProvider.PROVIDER_NAME) == null) {
            Security.addProvider(new BouncyCastleProvider());
        }
    }

    private CertTools() {
    }

    public static KeyMaterial generateSelfSigned() throws GeneralSecurityException, IOException {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("EC", BouncyCastleProvider.PROVIDER_NAME);
        generator.initialize(new ECGenParameterSpec("secp256r1"), RANDOM);
        KeyPair keyPair = generator.generateKeyPair();

        X500Name subject = new X500Name("CN=ShadowRelay Server");
        BigInteger serial = new BigInteger(127, RANDOM).add(BigInteger.ONE);
        long now = System.currentTimeMillis();
        Date notBefore = new Date(now - 24L * 60 * 60 * 1000);
        Date notAfter = new Date(now + 3650L * 24 * 60 * 60 * 1000);
        JcaX509v3CertificateBuilder builder = new JcaX509v3CertificateBuilder(
                subject, serial, notBefore, notAfter, subject, keyPair.getPublic());
        builder.addExtension(Extension.basicConstraints, true, new BasicConstraints(false));
        builder.addExtension(Extension.keyUsage, true, new KeyUsage(KeyUsage.digitalSignature));
        builder.addExtension(Extension.extendedKeyUsage, false,
                new ExtendedKeyUsage(KeyPurposeId.id_kp_serverAuth));
        X509Certificate certificate;
        try {
            ContentSigner signer = new JcaContentSignerBuilder("SHA256withECDSA")
                    .setProvider(BouncyCastleProvider.PROVIDER_NAME)
                    .build(keyPair.getPrivate());
            certificate = new JcaX509CertificateConverter()
                    .setProvider(BouncyCastleProvider.PROVIDER_NAME)
                    .getCertificate(builder.build(signer));
        } catch (org.bouncycastle.operator.OperatorCreationException e) {
            throw new GeneralSecurityException("生成自签证书失败: " + e.getMessage(), e);
        }
        certificate.checkValidity(new Date());
        certificate.verify(keyPair.getPublic());
        return new KeyMaterial(certificate, keyPair.getPrivate());
    }

    /** 生成并原子写入 server.crt / server.key；POSIX 上文件权限为 600。 */
    public static KeyMaterial generateAndSave(Path certFile, Path keyFile)
            throws GeneralSecurityException, IOException {
        KeyMaterial material = generateSelfSigned();
        ConfigStore.writeTextAtomic(certFile, toPem("CERTIFICATE", material.certificate().getEncoded()));
        ConfigStore.writeTextAtomic(keyFile, toPem("PRIVATE KEY", material.privateKey().getEncoded()));
        FilePermissions.ownerReadWrite(certFile);
        FilePermissions.ownerReadWrite(keyFile);
        return material;
    }

    public static KeyMaterial load(Path certFile, Path keyFile)
            throws IOException, GeneralSecurityException {
        String certPem = Files.readString(certFile, StandardCharsets.UTF_8);
        String keyPem = Files.readString(keyFile, StandardCharsets.UTF_8);
        byte[] certDer = decodePem(certPem, "CERTIFICATE");
        byte[] keyDer = decodePem(keyPem, "PRIVATE KEY");
        CertificateFactory factory = CertificateFactory.getInstance("X.509");
        X509Certificate certificate = (X509Certificate) factory.generateCertificate(
                new java.io.ByteArrayInputStream(certDer));
        PrivateKey privateKey;
        try {
            privateKey = KeyFactory.getInstance("EC").generatePrivate(new PKCS8EncodedKeySpec(keyDer));
        } catch (GeneralSecurityException e) {
            privateKey = KeyFactory.getInstance("RSA").generatePrivate(new PKCS8EncodedKeySpec(keyDer));
        }
        return new KeyMaterial(certificate, privateKey);
    }

    public static String toPem(String type, byte[] der) {
        String base64 = Base64.getMimeEncoder(64, new byte[]{'\n'}).encodeToString(der);
        return "-----BEGIN " + type + "-----\n" + base64 + "\n-----END " + type + "-----\n";
    }

    public static byte[] decodePem(String pem, String type) throws IOException {
        String begin = "-----BEGIN " + type + "-----";
        String end = "-----END " + type + "-----";
        int start = pem.indexOf(begin);
        int finish = pem.indexOf(end, start + begin.length());
        if (start < 0 || finish < 0) {
            throw new IOException("PEM 缺少 " + type + " 标记");
        }
        String body = pem.substring(start + begin.length(), finish).replaceAll("\\s++", "");
        try {
            return Base64.getDecoder().decode(body);
        } catch (IllegalArgumentException e) {
            throw new IOException("PEM Base64 内容损坏", e);
        }
    }
}
