package org.losergrid.api.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.datastax.oss.driver.api.core.metadata.EndPoint;
import com.datastax.oss.driver.api.core.ssl.SslEngineFactory;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.util.Optional;
import javax.net.ssl.SSLEngine;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class CassandraClientConfigTest {

    private static TlsTestCerts certs;

    @BeforeAll
    static void generateCerts() {
        certs = TlsTestCerts.generate();
    }

    @AfterAll
    static void cleanupCerts() {
        if (certs != null) {
            certs.close();
        }
    }

    private static CassandraConfig config(
            String username,
            String password,
            boolean tlsEnabled,
            String truststorePath,
            String truststorePassword,
            String keystorePath,
            String keystorePassword,
            boolean hostnameVerification) {
        CassandraConfig.Tls tls = new CassandraConfig.Tls() {
            @Override
            public boolean enabled() {
                return tlsEnabled;
            }

            @Override
            public Optional<String> truststorePath() {
                return Optional.ofNullable(truststorePath);
            }

            @Override
            public Optional<String> truststorePassword() {
                return Optional.ofNullable(truststorePassword);
            }

            @Override
            public Optional<String> keystorePath() {
                return Optional.ofNullable(keystorePath);
            }

            @Override
            public Optional<String> keystorePassword() {
                return Optional.ofNullable(keystorePassword);
            }

            @Override
            public boolean hostnameVerification() {
                return hostnameVerification;
            }
        };

        return new CassandraConfig() {
            @Override
            public boolean enabled() {
                return true;
            }

            @Override
            public String contactPoints() {
                return "localhost:9042";
            }

            @Override
            public String localDatacenter() {
                return "datacenter1";
            }

            @Override
            public String keyspace() {
                return "losergrid";
            }

            @Override
            public String replication() {
                return "{'class': 'SimpleStrategy', 'replication_factor': 1}";
            }

            @Override
            public boolean migrateOnStartup() {
                return true;
            }

            @Override
            public boolean createKeyspace() {
                return true;
            }

            @Override
            public Optional<String> username() {
                return Optional.ofNullable(username);
            }

            @Override
            public Optional<String> password() {
                return Optional.ofNullable(password);
            }

            @Override
            public Tls tls() {
                return tls;
            }
        };
    }

    private static EndPoint localhostEndPoint() {
        return new EndPoint() {
            @Override
            public SocketAddress resolve() {
                return new InetSocketAddress("localhost", 9042);
            }

            @Override
            public String asMetricPrefix() {
                return "localhost_9042";
            }
        };
    }

    @Test
    void defaultConfigHasNoCredentialsAndNoSsl() {
        CassandraClientConfig.ResolvedSecurity resolved = CassandraClientConfig.validateAndBuild(
                config(null, null, false, null, null, null, null, true));

        assertThat(resolved.credentials()).isEmpty();
        assertThat(resolved.sslEngineFactory()).isEmpty();
    }

    @Test
    void emptyStringsAreTreatedAsUnset() {
        CassandraClientConfig.ResolvedSecurity resolved = CassandraClientConfig.validateAndBuild(
                config("", "", false, "", "", "", "", true));

        assertThat(resolved.credentials()).isEmpty();
        assertThat(resolved.sslEngineFactory()).isEmpty();
    }

    @Test
    void authValidationRejectsIncompleteOrBlankValuesWithoutLeakingPassword() {
        String secret = "super-secret-pw-999";

        assertThatThrownBy(() -> CassandraClientConfig.validateAndBuild(
                config("alice", null, false, null, null, null, null, true)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("password");

        assertThatThrownBy(() -> CassandraClientConfig.validateAndBuild(
                config("alice", "", false, null, null, null, null, true)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("password");

        assertThatThrownBy(() -> CassandraClientConfig.validateAndBuild(
                config(null, secret, false, null, null, null, null, true)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("username")
                .hasMessageNotContaining(secret);

        assertThatThrownBy(() -> CassandraClientConfig.validateAndBuild(
                config("   ", secret, false, null, null, null, null, true)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("blank")
                .hasMessageNotContaining(secret);
    }

    @Test
    void credentialsToStringRedactsPassword() {
        CassandraClientConfig.Credentials creds = new CassandraClientConfig.Credentials("alice", "s3cr3t");
        assertThat(creds.toString()).contains("alice").doesNotContain("s3cr3t");
    }

    @Test
    void tlsDisabledRejectsTlsSettingsAndHostnameOverride() {
        String secret = "store-secret-123";

        assertThatThrownBy(() -> CassandraClientConfig.validateAndBuild(
                config(null, null, false, certs.clientTruststore().toString(), null, null, null, true)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("tls.enabled");

        assertThatThrownBy(() -> CassandraClientConfig.validateAndBuild(
                config(null, null, false, null, secret, null, null, true)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("tls.enabled")
                .hasMessageNotContaining(secret);

        assertThatThrownBy(() -> CassandraClientConfig.validateAndBuild(
                config(null, null, false, null, null, certs.clientKeystore().toString(), null, true)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("tls.enabled");

        assertThatThrownBy(() -> CassandraClientConfig.validateAndBuild(
                config(null, null, false, null, null, null, secret, true)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("tls.enabled")
                .hasMessageNotContaining(secret);

        assertThatThrownBy(() -> CassandraClientConfig.validateAndBuild(
                config(null, null, false, null, null, null, null, false)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("hostname-verification");
    }

    @Test
    void tlsEnabledWithDefaultTruststoreEnablesHostnameVerificationByDefault() {
        CassandraClientConfig.ResolvedSecurity resolved = CassandraClientConfig.validateAndBuild(
                config(null, null, true, null, null, null, null, true));

        assertThat(resolved.sslEngineFactory()).isPresent();
        SslEngineFactory factory = resolved.sslEngineFactory().get();
        SSLEngine engine = factory.newSslEngine(localhostEndPoint());
        assertThat(engine.getSSLParameters().getEndpointIdentificationAlgorithm()).isEqualTo("HTTPS");
    }

    @Test
    void tlsEnabledWithHostnameVerificationOffDisablesEndpointIdentification() {
        CassandraClientConfig.ResolvedSecurity resolved = CassandraClientConfig.validateAndBuild(
                config(null, null, true, certs.clientTruststore().toString(),
                        TlsTestCerts.TRUST_STORE_PASSWORD, null, null, false));

        assertThat(resolved.sslEngineFactory()).isPresent();
        SSLEngine engine = resolved.sslEngineFactory().get().newSslEngine(localhostEndPoint());
        assertThat(engine.getSSLParameters().getEndpointIdentificationAlgorithm()).isNull();
    }

    @Test
    void tlsValidationRejectsBadTruststoresWithoutLeakingPassword(@TempDir Path tempDir) throws Exception {
        String wrongPw = "wrong-trust-pw-xyz";
        Path missing = tempDir.resolve("does-not-exist.p12");
        Path corrupt = tempDir.resolve("corrupt.p12");
        Files.writeString(corrupt, "not a keystore");

        assertThatThrownBy(() -> CassandraClientConfig.validateAndBuild(
                config(null, null, true, "   ", null, null, null, true)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("truststore-path");

        assertThatThrownBy(() -> CassandraClientConfig.validateAndBuild(
                config(null, null, true, null, wrongPw, null, null, true)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("truststore-path")
                .hasMessageNotContaining(wrongPw);

        assertThatThrownBy(() -> CassandraClientConfig.validateAndBuild(
                config(null, null, true, missing.toString(), wrongPw, null, null, true)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("missing or unreadable")
                .hasMessageNotContaining(wrongPw);

        assertThatThrownBy(() -> CassandraClientConfig.validateAndBuild(
                config(null, null, true, tempDir.toString(), null, null, null, true)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("missing or unreadable");

        assertThatThrownBy(() -> CassandraClientConfig.validateAndBuild(
                config(null, null, true, corrupt.toString(), wrongPw, null, null, true)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Failed to load Cassandra TLS truststore")
                .hasMessageNotContaining(wrongPw);

        assertThatThrownBy(() -> CassandraClientConfig.validateAndBuild(
                config(null, null, true, certs.clientTruststore().toString(), wrongPw, null, null, true)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Failed to load Cassandra TLS truststore")
                .hasMessageNotContaining(wrongPw);

        // Empty truststore (no trusted cert entries) -> rejected
        Path emptyStore = tempDir.resolve("empty.p12");
        KeyStore empty = KeyStore.getInstance("PKCS12");
        empty.load(null, null);
        try (OutputStream out = Files.newOutputStream(emptyStore)) {
            empty.store(out, TlsTestCerts.TRUST_STORE_PASSWORD.toCharArray());
        }
        assertThatThrownBy(() -> CassandraClientConfig.validateAndBuild(
                config(null, null, true, emptyStore.toString(),
                        TlsTestCerts.TRUST_STORE_PASSWORD, null, null, true)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("no trusted certificate entries")
                .hasMessageNotContaining(TlsTestCerts.TRUST_STORE_PASSWORD);
    }

    @Test
    void tlsAcceptsPasswordlessTruststore(@TempDir Path tempDir) throws Exception {
        KeyStore source = KeyStore.getInstance("PKCS12");
        try (InputStream in = Files.newInputStream(certs.clientTruststore())) {
            source.load(in, TlsTestCerts.TRUST_STORE_PASSWORD.toCharArray());
        }
        Path jksNoPw = tempDir.resolve("trust-nopw.jks");
        KeyStore jks = KeyStore.getInstance("JKS");
        jks.load(null, null);
        jks.setCertificateEntry("test-ca", source.getCertificate("test-ca"));
        try (OutputStream out = Files.newOutputStream(jksNoPw)) {
            jks.store(out, new char[0]);
        }

        CassandraClientConfig.ResolvedSecurity resolved = CassandraClientConfig.validateAndBuild(
                config(null, null, true, jksNoPw.toString(), null, null, null, true));
        assertThat(resolved.sslEngineFactory()).isPresent();
    }

    @Test
    void tlsValidationRejectsBadKeystoresWithoutLeakingPassword(@TempDir Path tempDir) throws IOException {
        String wrongPw = "wrong-key-pw-abc";
        Path missing = tempDir.resolve("missing-client.p12");

        assertThatThrownBy(() -> CassandraClientConfig.validateAndBuild(
                config(null, null, true, null, null, "   ", wrongPw, true)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("keystore-path")
                .hasMessageNotContaining(wrongPw);

        assertThatThrownBy(() -> CassandraClientConfig.validateAndBuild(
                config(null, null, true, null, null, certs.clientKeystore().toString(), null, true)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("keystore-password");

        assertThatThrownBy(() -> CassandraClientConfig.validateAndBuild(
                config(null, null, true, null, null, null, wrongPw, true)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("keystore-path")
                .hasMessageNotContaining(wrongPw);

        assertThatThrownBy(() -> CassandraClientConfig.validateAndBuild(
                config(null, null, true, null, null, missing.toString(), wrongPw, true)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("missing or unreadable")
                .hasMessageNotContaining(wrongPw);

        assertThatThrownBy(() -> CassandraClientConfig.validateAndBuild(
                config(null, null, true, null, null, certs.clientKeystore().toString(), wrongPw, true)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Failed to load Cassandra TLS keystore")
                .hasMessageNotContaining(wrongPw);

        // Truststore passed as keystore has no private key entries -> rejected
        assertThatThrownBy(() -> CassandraClientConfig.validateAndBuild(
                config(null, null, true, null, null,
                        certs.clientTruststore().toString(), TlsTestCerts.TRUST_STORE_PASSWORD, true)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("no private key entries")
                .hasMessageNotContaining(TlsTestCerts.TRUST_STORE_PASSWORD);
    }

    @Test
    void tlsAcceptsValidTruststoreAndClientKeystoreForMtls() {
        CassandraClientConfig.ResolvedSecurity resolved = CassandraClientConfig.validateAndBuild(
                config("appuser", "app-pw", true,
                        certs.clientTruststore().toString(), TlsTestCerts.TRUST_STORE_PASSWORD,
                        certs.clientKeystore().toString(), TlsTestCerts.CLIENT_STORE_PASSWORD,
                        true));

        assertThat(resolved.credentials()).contains(new CassandraClientConfig.Credentials("appuser", "app-pw"));
        assertThat(resolved.sslEngineFactory()).isPresent();
        SSLEngine engine = resolved.sslEngineFactory().get().newSslEngine(localhostEndPoint());
        assertThat(engine.getSSLParameters().getEndpointIdentificationAlgorithm()).isEqualTo("HTTPS");
    }
}
