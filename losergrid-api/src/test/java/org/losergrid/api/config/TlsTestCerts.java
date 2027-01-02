package org.losergrid.api.config;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManagerFactory;

/**
 * Generates throwaway PKCS12 certificates and stores at test time using {@code keytool}.
 * All material lives in a temporary directory deleted on {@link #close()}.
 */
final class TlsTestCerts implements AutoCloseable {

    static final String SERVER_STORE_PASSWORD = "changeit-server";
    static final String TRUST_STORE_PASSWORD = "changeit-trust";
    static final String CLIENT_STORE_PASSWORD = "changeit-client";
    static final String CA_STORE_PASSWORD = "changeit-ca";

    private final Path dir;
    private final Path serverKeystore;
    private final Path serverWrongHostKeystore;
    private final Path clientKeystore;
    private final Path clientTruststore;
    private final Path serverTruststore;
    private final Path untrustedTruststore;

    private TlsTestCerts(Path dir) {
        this.dir = dir;
        this.serverKeystore = dir.resolve("server.p12");
        this.serverWrongHostKeystore = dir.resolve("server-wrong-host.p12");
        this.clientKeystore = dir.resolve("client.p12");
        this.clientTruststore = dir.resolve("client-truststore.p12");
        this.serverTruststore = dir.resolve("server-truststore.p12");
        this.untrustedTruststore = dir.resolve("untrusted-truststore.p12");
    }

    static TlsTestCerts generate() {
        try {
            Path dir = Files.createTempDirectory("losergrid-tls-");
            TlsTestCerts certs = new TlsTestCerts(dir);
            try {
                certs.generateAll();
                return certs;
            } catch (RuntimeException | Error e) {
                certs.close();
                throw e;
            }
        } catch (IOException e) {
            throw new IllegalStateException("Failed to create temp directory for TLS test certs", e);
        }
    }

    private void generateAll() {
        String keytool = Path.of(System.getProperty("java.home"), "bin", "keytool").toString();

        Path caKeystore = dir.resolve("ca.p12");
        Path caCert = dir.resolve("ca.crt");
        // Test CA
        runKeytool(keytool, "-genkeypair", "-storetype", "PKCS12",
                "-alias", "ca",
                "-keystore", caKeystore.toString(),
                "-storepass", CA_STORE_PASSWORD,
                "-keypass", CA_STORE_PASSWORD,
                "-keyalg", "RSA", "-keysize", "2048",
                "-validity", "7",
                "-dname", "CN=Losergrid Test CA",
                "-ext", "bc:c=ca:true",
                "-ext", "ku:c=keyCertSign,cRLSign",
                "-noprompt");
        runKeytool(keytool, "-exportcert", "-rfc",
                "-alias", "ca",
                "-keystore", caKeystore.toString(),
                "-storepass", CA_STORE_PASSWORD,
                "-file", caCert.toString());

        // Server keystore (valid for localhost and 127.0.0.1)
        generateSignedLeaf(keytool, caKeystore, caCert, serverKeystore, "server",
                SERVER_STORE_PASSWORD, "CN=localhost", "san=dns:localhost,ip:127.0.0.1", "serverAuth");

        // Server keystore with mismatched hostname
        generateSignedLeaf(keytool, caKeystore, caCert, serverWrongHostKeystore, "server",
                SERVER_STORE_PASSWORD, "CN=wrong-host.invalid", "san=dns:wrong-host.invalid", "serverAuth");

        // Client keystore (mTLS)
        generateSignedLeaf(keytool, caKeystore, caCert, clientKeystore, "client",
                CLIENT_STORE_PASSWORD, "CN=losergrid-client", null, "clientAuth");

        // Truststores trusting the test CA
        importCertToStore(keytool, caCert, clientTruststore, "test-ca", TRUST_STORE_PASSWORD);
        importCertToStore(keytool, caCert, serverTruststore, "test-ca", TRUST_STORE_PASSWORD);

        // Separate untrusted CA + truststore
        Path untrustedCaKeystore = dir.resolve("untrusted-ca.p12");
        Path untrustedCaCert = dir.resolve("untrusted-ca.crt");
        runKeytool(keytool, "-genkeypair", "-storetype", "PKCS12",
                "-alias", "untrusted-ca",
                "-keystore", untrustedCaKeystore.toString(),
                "-storepass", CA_STORE_PASSWORD,
                "-keypass", CA_STORE_PASSWORD,
                "-keyalg", "RSA", "-keysize", "2048",
                "-validity", "7",
                "-dname", "CN=Untrusted Other CA",
                "-ext", "bc:c=ca:true",
                "-ext", "ku:c=keyCertSign,cRLSign",
                "-noprompt");
        runKeytool(keytool, "-exportcert", "-rfc",
                "-alias", "untrusted-ca",
                "-keystore", untrustedCaKeystore.toString(),
                "-storepass", CA_STORE_PASSWORD,
                "-file", untrustedCaCert.toString());
        importCertToStore(keytool, untrustedCaCert, untrustedTruststore, "untrusted-ca", TRUST_STORE_PASSWORD);
    }

    private void generateSignedLeaf(
            String keytool,
            Path caKeystore,
            Path caCert,
            Path targetKeystore,
            String alias,
            String password,
            String dname,
            String sanExt,
            String ekuExt) {
        Path csr = dir.resolve(targetKeystore.getFileName() + ".csr");
        Path signedCert = dir.resolve(targetKeystore.getFileName() + ".crt");

        runKeytool(keytool, "-genkeypair", "-storetype", "PKCS12",
                "-alias", alias,
                "-keystore", targetKeystore.toString(),
                "-storepass", password,
                "-keypass", password,
                "-keyalg", "RSA", "-keysize", "2048",
                "-validity", "7",
                "-dname", dname,
                "-noprompt");

        runKeytool(keytool, "-certreq",
                "-alias", alias,
                "-keystore", targetKeystore.toString(),
                "-storepass", password,
                "-file", csr.toString());

        if (sanExt != null) {
            runKeytool(keytool, "-gencert", "-rfc",
                    "-alias", "ca",
                    "-keystore", caKeystore.toString(),
                    "-storepass", CA_STORE_PASSWORD,
                    "-infile", csr.toString(),
                    "-outfile", signedCert.toString(),
                    "-validity", "7",
                    "-ext", "bc=ca:false",
                    "-ext", "eku=" + ekuExt,
                    "-ext", sanExt);
        } else {
            runKeytool(keytool, "-gencert", "-rfc",
                    "-alias", "ca",
                    "-keystore", caKeystore.toString(),
                    "-storepass", CA_STORE_PASSWORD,
                    "-infile", csr.toString(),
                    "-outfile", signedCert.toString(),
                    "-validity", "7",
                    "-ext", "bc=ca:false",
                    "-ext", "eku=" + ekuExt);
        }

        // Import CA cert first, then the signed leaf cert to establish the chain
        runKeytool(keytool, "-importcert", "-noprompt",
                "-alias", "ca",
                "-keystore", targetKeystore.toString(),
                "-storepass", password,
                "-file", caCert.toString());
        runKeytool(keytool, "-importcert", "-noprompt",
                "-alias", alias,
                "-keystore", targetKeystore.toString(),
                "-storepass", password,
                "-file", signedCert.toString());
    }

    private static void importCertToStore(
            String keytool, Path certFile, Path storeFile, String alias, String password) {
        runKeytool(keytool, "-importcert", "-noprompt",
                "-storetype", "PKCS12",
                "-alias", alias,
                "-keystore", storeFile.toString(),
                "-storepass", password,
                "-file", certFile.toString());
    }

    private static void runKeytool(String... args) {
        ProcessBuilder pb = new ProcessBuilder(List.of(args));
        pb.redirectErrorStream(true);
        try {
            Process p = pb.start();
            String output = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            int code = p.waitFor();
            if (code != 0) {
                throw new IllegalStateException("keytool failed (exit " + code + "): " + output);
            }
        } catch (IOException e) {
            throw new IllegalStateException("Failed to execute keytool", e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted waiting for keytool", e);
        }
    }

    SSLContext createClientSslContext(boolean includeClientCert) {
        try {
            KeyStore trustStore = KeyStore.getInstance("PKCS12");
            try (InputStream in = Files.newInputStream(clientTruststore)) {
                trustStore.load(in, TRUST_STORE_PASSWORD.toCharArray());
            }
            TrustManagerFactory tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
            tmf.init(trustStore);

            KeyManagerFactory kmf = null;
            if (includeClientCert) {
                KeyStore keyStore = KeyStore.getInstance("PKCS12");
                try (InputStream in = Files.newInputStream(clientKeystore)) {
                    keyStore.load(in, CLIENT_STORE_PASSWORD.toCharArray());
                }
                kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
                kmf.init(keyStore, CLIENT_STORE_PASSWORD.toCharArray());
            }

            SSLContext ctx = SSLContext.getInstance("TLS");
            ctx.init(kmf != null ? kmf.getKeyManagers() : null, tmf.getTrustManagers(), null);
            return ctx;
        } catch (Exception e) {
            throw new IllegalStateException("Failed to build test client SSLContext", e);
        }
    }

    Path dir() {
        return dir;
    }

    Path serverKeystore() {
        return serverKeystore;
    }

    Path serverWrongHostKeystore() {
        return serverWrongHostKeystore;
    }

    Path clientKeystore() {
        return clientKeystore;
    }

    Path clientTruststore() {
        return clientTruststore;
    }

    Path serverTruststore() {
        return serverTruststore;
    }

    Path untrustedTruststore() {
        return untrustedTruststore;
    }

    @Override
    public void close() {
        try (Stream<Path> walk = Files.walk(dir)) {
            walk.sorted(Comparator.reverseOrder()).forEach(path -> {
                try {
                    Files.deleteIfExists(path);
                } catch (IOException ignored) {
                    // Best-effort cleanup of temp test directory
                }
            });
        } catch (IOException ignored) {
            // Best-effort cleanup
        }
    }
}
