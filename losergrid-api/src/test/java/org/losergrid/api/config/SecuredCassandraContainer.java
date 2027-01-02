package org.losergrid.api.config;

import com.datastax.oss.driver.api.core.CqlSession;
import com.datastax.oss.driver.api.core.config.DefaultDriverOption;
import com.datastax.oss.driver.api.core.config.DriverConfigLoader;
import com.datastax.oss.driver.api.core.cql.Row;
import com.datastax.oss.driver.api.core.ssl.ProgrammaticSslEngineFactory;
import java.net.InetSocketAddress;
import java.nio.file.Path;
import java.time.Duration;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.utility.MountableFile;

/**
 * Starts a Cassandra 5.0 container configured with {@code PasswordAuthenticator},
 * {@code CassandraAuthorizer}, and required client TLS ({@code optional: false}).
 */
final class SecuredCassandraContainer implements AutoCloseable {

    static final String SUPERUSER = "cassandra";
    static final String SUPERUSER_PASSWORD = "cassandra";
    static final String LOCAL_DC = "datacenter1";
    private static final int CQL_PORT = 9042;

    private final GenericContainer<?> container;
    private final TlsTestCerts certs;
    private final boolean requireClientAuth;

    SecuredCassandraContainer(TlsTestCerts certs, Path serverKeystore, boolean requireClientAuth) {
        this.certs = certs;
        this.requireClientAuth = requireClientAuth;

        StringBuilder tlsBlock = new StringBuilder();
        tlsBlock.append("client_encryption_options:\\n");
        tlsBlock.append("  enabled: true\\n");
        tlsBlock.append("  optional: false\\n");
        tlsBlock.append("  keystore: /etc/cassandra/tls/server.p12\\n");
        tlsBlock.append("  keystore_password: ").append(TlsTestCerts.SERVER_STORE_PASSWORD).append("\\n");
        tlsBlock.append("  store_type: PKCS12\\n");
        tlsBlock.append("  require_client_auth: ").append(requireClientAuth).append("\\n");
        if (requireClientAuth) {
            tlsBlock.append("  truststore: /etc/cassandra/tls/server-truststore.p12\\n");
            tlsBlock.append("  truststore_password: ").append(TlsTestCerts.TRUST_STORE_PASSWORD).append("\\n");
        }

        String startupScript = String.join("\n",
                "set -euo pipefail",
                "cp /etc/cassandra/cassandra.yaml /tmp/cassandra.yaml.orig",
                "sed -i 's/^authenticator: .*/authenticator: PasswordAuthenticator/' /etc/cassandra/cassandra.yaml",
                "sed -i 's/^authorizer: .*/authorizer: CassandraAuthorizer/' /etc/cassandra/cassandra.yaml",
                "sed -i '/^client_encryption_options:/,/^internode_compression:/{/^internode_compression:/!d;}' /etc/cassandra/cassandra.yaml",
                "printf '\\n" + tlsBlock + "' >> /etc/cassandra/cassandra.yaml",
                "exec docker-entrypoint.sh cassandra -f");

        this.container = new GenericContainer<>("cassandra:5.0")
                .withExposedPorts(CQL_PORT)
                .withEnv("MAX_HEAP_SIZE", "512M")
                .withEnv("HEAP_NEWSIZE", "128M")
                .withEnv("CASSANDRA_DC", LOCAL_DC)
                .withEnv("CASSANDRA_ENDPOINT_SNITCH", "GossipingPropertyFileSnitch")
                .withEnv("JVM_OPTS", "-Dcassandra.skip_wait_for_gossip_to_settle=0 -Dcassandra.initial_token=0")
                .withCopyFileToContainer(
                        MountableFile.forHostPath(serverKeystore, 0644),
                        "/etc/cassandra/tls/server.p12")
                .withCreateContainerCmdModifier(cmd -> cmd.withEntrypoint("/bin/bash", "-c", startupScript))
                .waitingFor(Wait.forLogMessage(".*Starting listening for CQL clients.*", 1)
                        .withStartupTimeout(Duration.ofMinutes(3)));

        if (requireClientAuth) {
            this.container.withCopyFileToContainer(
                    MountableFile.forHostPath(certs.serverTruststore(), 0644),
                    "/etc/cassandra/tls/server-truststore.p12");
        }
    }

    void start() {
        container.start();
        awaitSuperuserReady();
    }

    private void awaitSuperuserReady() {
        long deadlineNanos = System.nanoTime() + Duration.ofSeconds(90).toNanos();
        Throwable lastError = null;
        while (System.nanoTime() < deadlineNanos) {
            try (CqlSession session = openSuperuserSession(false)) {
                Row row = session.execute(
                        "SELECT role FROM system_auth.roles WHERE role = 'cassandra'").one();
                if (row != null) {
                    return;
                }
            } catch (Throwable t) {
                lastError = t;
            }
            try {
                Thread.sleep(1000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("Interrupted waiting for Cassandra system_auth readiness", e);
            }
        }
        throw new IllegalStateException("Cassandra superuser role did not become ready in time", lastError);
    }

    CqlSession openSuperuserSession() {
        return openSuperuserSession(true);
    }

    private CqlSession openSuperuserSession(boolean verifyHostname) {
        DriverConfigLoader loader = DriverConfigLoader.programmaticBuilder()
                .withDuration(DefaultDriverOption.REQUEST_TIMEOUT, Duration.ofSeconds(10))
                .withDuration(DefaultDriverOption.CONNECTION_INIT_QUERY_TIMEOUT, Duration.ofSeconds(10))
                .withDuration(DefaultDriverOption.METADATA_SCHEMA_REQUEST_TIMEOUT, Duration.ofSeconds(10))
                .build();
        return CqlSession.builder()
                .withConfigLoader(loader)
                .addContactPoint(contactPoint())
                .withLocalDatacenter(LOCAL_DC)
                .withAuthCredentials(SUPERUSER, SUPERUSER_PASSWORD)
                .withSslEngineFactory(new ProgrammaticSslEngineFactory(
                        certs.createClientSslContext(requireClientAuth), null, verifyHostname))
                .build();
    }

    InetSocketAddress contactPoint() {
        return new InetSocketAddress(container.getHost(), container.getMappedPort(CQL_PORT));
    }

    String contactPointString() {
        InetSocketAddress cp = contactPoint();
        return cp.getHostString() + ":" + cp.getPort();
    }

    String localDatacenter() {
        return LOCAL_DC;
    }

    @Override
    public void close() {
        container.stop();
    }
}
