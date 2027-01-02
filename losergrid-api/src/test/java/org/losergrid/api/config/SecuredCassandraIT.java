package org.losergrid.api.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.datastax.oss.driver.api.core.AllNodesFailedException;
import com.datastax.oss.driver.api.core.CqlSession;
import com.datastax.oss.driver.api.core.auth.AuthenticationException;
import com.datastax.oss.driver.api.core.servererrors.UnauthorizedException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Path;
import java.security.cert.CertificateException;
import java.util.Optional;
import javax.net.ssl.SSLHandshakeException;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.losergrid.core.model.Application;
import org.losergrid.core.model.Entity;
import org.losergrid.core.model.Organization;
import org.losergrid.indexer.Telemetry;

/**
 * End-to-end integration tests for connecting {@link CqlStorage} to Cassandra 5.0 with
 * {@code PasswordAuthenticator}, {@code CassandraAuthorizer}, required TLS, and mTLS.
 *
 * <p>Starts one Cassandra container at a time to stay within local Docker memory limits.
 */
class SecuredCassandraIT {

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
            SecuredCassandraContainer cassandra,
            String keyspace,
            boolean createKeyspace,
            String username,
            String password,
            boolean tlsEnabled,
            Path truststorePath,
            String truststorePassword,
            Path keystorePath,
            String keystorePassword,
            boolean hostnameVerification) {
        CassandraConfig.Tls tls = new CassandraConfig.Tls() {
            @Override
            public boolean enabled() {
                return tlsEnabled;
            }

            @Override
            public Optional<String> truststorePath() {
                return Optional.ofNullable(truststorePath).map(Path::toString);
            }

            @Override
            public Optional<String> truststorePassword() {
                return Optional.ofNullable(truststorePassword);
            }

            @Override
            public Optional<String> keystorePath() {
                return Optional.ofNullable(keystorePath).map(Path::toString);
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
                return cassandra.contactPointString();
            }

            @Override
            public String localDatacenter() {
                return cassandra.localDatacenter();
            }

            @Override
            public String keyspace() {
                return keyspace;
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
                return createKeyspace;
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

    private static boolean hasCause(Throwable error, Class<? extends Throwable> type) {
        Throwable cur = error;
        int depth = 0;
        while (cur != null && depth < 12) {
            if (type.isInstance(cur)) {
                return true;
            }
            for (Throwable sup : cur.getSuppressed()) {
                if (hasCause(sup, type)) {
                    return true;
                }
            }
            cur = cur.getCause();
            depth++;
        }
        return false;
    }

    private static boolean allErrorsContainCause(AllNodesFailedException ex, Class<? extends Throwable> type) {
        return ex.getAllErrors().values().stream()
                .flatMap(java.util.List::stream)
                .anyMatch(e -> hasCause(e, type));
    }

    private static String fullExceptionText(Throwable error) {
        StringBuilder sb = new StringBuilder();
        Throwable cur = error;
        int depth = 0;
        while (cur != null && depth < 12) {
            sb.append(cur.getClass().getName()).append(": ").append(cur.getMessage()).append('\n');
            for (Throwable sup : cur.getSuppressed()) {
                sb.append("  suppressed: ").append(sup.getClass().getName())
                        .append(": ").append(sup.getMessage()).append('\n');
            }
            cur = cur.getCause();
            depth++;
        }
        if (error instanceof AllNodesFailedException anfe) {
            anfe.getAllErrors().values().stream()
                    .flatMap(java.util.List::stream)
                    .forEach(e -> sb.append("  nodeError: ").append(fullExceptionText(e)));
        }
        return sb.toString();
    }

    private static void verifyMigrateWriteAndRead(CqlStorage storage, ObjectMapper mapper, String orgName) {
        Organization org = storage.tenants().createOrganization(orgName);
        Application app = storage.tenants().createApplication(org.name(), "demo");
        Entity created = storage.entities().create(
                app.id(), "widgets", mapper.createObjectNode().put("name", "sprocket").put("count", 3));
        assertThat(storage.entities().findById(app.id(), "widgets", created.uuid()))
                .get()
                .satisfies(e -> assertThat(e.properties().get("count").asInt()).isEqualTo(3));
    }

    @Test
    void authTlsUntrustedCertAndRestrictedRole() {
        ObjectMapper mapper = new ObjectMapper();
        try (SecuredCassandraContainer cassandra =
                new SecuredCassandraContainer(certs, certs.serverKeystore(), false)) {
            cassandra.start();

            // 1. Connect, migrate, write and read over TLS + PasswordAuthenticator (hostname verification on)
            CqlStorage valid = new CqlStorage(
                    config(cassandra, "secured_ok_ks", true,
                            SecuredCassandraContainer.SUPERUSER, SecuredCassandraContainer.SUPERUSER_PASSWORD,
                            true, certs.clientTruststore(), TlsTestCerts.TRUST_STORE_PASSWORD,
                            null, null, true),
                    mapper, Telemetry.noop());
            try {
                valid.init();
                verifyMigrateWriteAndRead(valid, mapper, "securedorg");
            } finally {
                valid.close();
            }

            // 2. Wrong password fails and does not leak password
            String wrongPassword = "definitely-wrong-password-123";
            CqlStorage badPw = new CqlStorage(
                    config(cassandra, "secured_badpw_ks", true,
                            SecuredCassandraContainer.SUPERUSER, wrongPassword,
                            true, certs.clientTruststore(), TlsTestCerts.TRUST_STORE_PASSWORD,
                            null, null, true),
                    mapper, Telemetry.noop());
            try {
                assertThatThrownBy(badPw::init)
                        .isInstanceOf(AllNodesFailedException.class)
                        .satisfies(ex -> {
                            assertThat(allErrorsContainCause((AllNodesFailedException) ex,
                                    AuthenticationException.class))
                                    .as("expected AuthenticationException cause, got: %s", fullExceptionText(ex))
                                    .isTrue();
                            assertThat(fullExceptionText(ex)).doesNotContain(wrongPassword);
                        });
            } finally {
                badPw.close();
            }

            // 3. Untrusted server certificate fails TLS handshake
            CqlStorage untrusted = new CqlStorage(
                    config(cassandra, "secured_untrusted_ks", true,
                            SecuredCassandraContainer.SUPERUSER, SecuredCassandraContainer.SUPERUSER_PASSWORD,
                            true, certs.untrustedTruststore(), TlsTestCerts.TRUST_STORE_PASSWORD,
                            null, null, true),
                    mapper, Telemetry.noop());
            try {
                assertThatThrownBy(untrusted::init)
                        .isInstanceOf(AllNodesFailedException.class)
                        .satisfies(ex -> assertThat(allErrorsContainCause((AllNodesFailedException) ex,
                                SSLHandshakeException.class))
                                .as("expected SSLHandshakeException cause, got: %s", fullExceptionText(ex))
                                .isTrue());
            } finally {
                untrusted.close();
            }

            // 4. Restricted role fails with createKeyspace=true and succeeds with createKeyspace=false
            try (CqlSession admin = cassandra.openSuperuserSession()) {
                admin.execute("CREATE KEYSPACE IF NOT EXISTS restricted_ks "
                        + "WITH replication = {'class': 'SimpleStrategy', 'replication_factor': 1}");
                admin.execute("CREATE ROLE IF NOT EXISTS limited_app "
                        + "WITH PASSWORD = 'limited-app-password' AND LOGIN = true AND SUPERUSER = false");
                admin.execute("GRANT ALL PERMISSIONS ON KEYSPACE restricted_ks TO limited_app");
            }

            CqlStorage limitedDefault = new CqlStorage(
                    config(cassandra, "restricted_ks", true,
                            "limited_app", "limited-app-password",
                            true, certs.clientTruststore(), TlsTestCerts.TRUST_STORE_PASSWORD,
                            null, null, true),
                    mapper, Telemetry.noop());
            try {
                assertThatThrownBy(limitedDefault::init)
                        .isInstanceOf(UnauthorizedException.class)
                        .hasMessageContaining("CREATE");
            } finally {
                limitedDefault.close();
            }

            CqlStorage limitedSkipKeyspace = new CqlStorage(
                    config(cassandra, "restricted_ks", false,
                            "limited_app", "limited-app-password",
                            true, certs.clientTruststore(), TlsTestCerts.TRUST_STORE_PASSWORD,
                            null, null, true),
                    mapper, Telemetry.noop());
            try {
                limitedSkipKeyspace.init();
                verifyMigrateWriteAndRead(limitedSkipKeyspace, mapper, "limitedorg");
            } finally {
                limitedSkipKeyspace.close();
            }
        }
    }

    @Test
    void hostnameMismatchAndMutualTls() {
        ObjectMapper mapper = new ObjectMapper();
        try (SecuredCassandraContainer cassandra =
                new SecuredCassandraContainer(certs, certs.serverWrongHostKeystore(), true)) {
            cassandra.start();

            // 1. Valid truststore + client keystore, hostname verification ON (default) -> fails hostname check
            CqlStorage mismatch = new CqlStorage(
                    config(cassandra, "mtls_mismatch_ks", true,
                            SecuredCassandraContainer.SUPERUSER, SecuredCassandraContainer.SUPERUSER_PASSWORD,
                            true, certs.clientTruststore(), TlsTestCerts.TRUST_STORE_PASSWORD,
                            certs.clientKeystore(), TlsTestCerts.CLIENT_STORE_PASSWORD, true),
                    mapper, Telemetry.noop());
            try {
                assertThatThrownBy(mismatch::init)
                        .isInstanceOf(AllNodesFailedException.class)
                        .satisfies(ex -> {
                            AllNodesFailedException anfe = (AllNodesFailedException) ex;
                            assertThat(allErrorsContainCause(anfe, CertificateException.class)
                                    || allErrorsContainCause(anfe, SSLHandshakeException.class))
                                    .as("expected hostname mismatch TLS error, got: %s", fullExceptionText(ex))
                                    .isTrue();
                            assertThat(fullExceptionText(ex)).containsIgnoringCase("localhost");
                        });
            } finally {
                mismatch.close();
            }

            // 2. No client keystore against require_client_auth=true -> fails TLS handshake
            CqlStorage noClientCert = new CqlStorage(
                    config(cassandra, "mtls_nocert_ks", true,
                            SecuredCassandraContainer.SUPERUSER, SecuredCassandraContainer.SUPERUSER_PASSWORD,
                            true, certs.clientTruststore(), TlsTestCerts.TRUST_STORE_PASSWORD,
                            null, null, false),
                    mapper, Telemetry.noop());
            try {
                assertThatThrownBy(noClientCert::init)
                        .isInstanceOf(AllNodesFailedException.class)
                        .satisfies(ex -> assertThat(allErrorsContainCause((AllNodesFailedException) ex,
                                SSLHandshakeException.class))
                                .as("expected SSLHandshakeException for missing client cert, got: %s",
                                        fullExceptionText(ex))
                                .isTrue());
            } finally {
                noClientCert.close();
            }

            // 3. Valid client keystore + hostname verification explicitly disabled -> connects, migrates, reads/writes
            CqlStorage mtlsOk = new CqlStorage(
                    config(cassandra, "mtls_ok_ks", true,
                            SecuredCassandraContainer.SUPERUSER, SecuredCassandraContainer.SUPERUSER_PASSWORD,
                            true, certs.clientTruststore(), TlsTestCerts.TRUST_STORE_PASSWORD,
                            certs.clientKeystore(), TlsTestCerts.CLIENT_STORE_PASSWORD, false),
                    mapper, Telemetry.noop());
            try {
                mtlsOk.init();
                verifyMigrateWriteAndRead(mtlsOk, mapper, "mtlsorg");
            } finally {
                mtlsOk.close();
            }
        }
    }
}
