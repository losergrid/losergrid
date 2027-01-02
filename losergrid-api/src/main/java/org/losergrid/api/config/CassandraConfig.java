package org.losergrid.api.config;

import io.smallrye.config.ConfigMapping;
import io.smallrye.config.WithDefault;
import java.util.Optional;

@ConfigMapping(prefix = "losergrid.cassandra")
public interface CassandraConfig {

    @WithDefault("true")
    boolean enabled();

    @WithDefault("localhost:9042")
    String contactPoints();

    @WithDefault("datacenter1")
    String localDatacenter();

    @WithDefault("losergrid")
    String keyspace();

    @WithDefault("{'class': 'SimpleStrategy', 'replication_factor': 1}")
    String replication();

    @WithDefault("true")
    boolean migrateOnStartup();

    /**
     * When {@code false}, startup migrations skip {@code CREATE KEYSPACE IF NOT EXISTS} and run
     * only the table migrations. Use with roles limited to an existing keyspace.
     */
    @WithDefault("true")
    boolean createKeyspace();

    /** Optional username for Cassandra {@code PasswordAuthenticator}. Requires {@link #password()}. */
    Optional<String> username();

    /** Optional password for Cassandra {@code PasswordAuthenticator}. Requires {@link #username()}. */
    Optional<String> password();

    Tls tls();

    interface Tls {
        /** Enables TLS for Cassandra client connections. */
        @WithDefault("false")
        boolean enabled();

        /**
         * Path to a truststore (PKCS12 or JKS) containing the CA or server certificate.
         * When omitted with TLS enabled, the JVM default truststore is used.
         */
        Optional<String> truststorePath();

        /** Optional password for {@link #truststorePath()}. */
        Optional<String> truststorePassword();

        /**
         * Optional path to a client keystore (PKCS12 or JKS) for mutual TLS (mTLS).
         * Requires {@link #keystorePassword()}.
         */
        Optional<String> keystorePath();

        /** Password for {@link #keystorePath()}. Required when {@link #keystorePath()} is set. */
        Optional<String> keystorePassword();

        /**
         * Verifies the server certificate hostname/IP SAN matches the contact point.
         * Enabled by default whenever TLS is enabled.
         */
        @WithDefault("true")
        boolean hostnameVerification();
    }
}
