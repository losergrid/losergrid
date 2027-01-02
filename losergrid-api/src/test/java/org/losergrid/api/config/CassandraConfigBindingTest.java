package org.losergrid.api.config;

import static org.assertj.core.api.Assertions.assertThat;

import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.QuarkusTestProfile;
import io.quarkus.test.junit.TestProfile;
import jakarta.inject.Inject;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Verifies SmallRye Config binds every new {@code losergrid.cassandra.*} property name accurately
 * without starting Cassandra.
 */
@QuarkusTest
@TestProfile(CassandraConfigBindingTest.Profile.class)
class CassandraConfigBindingTest {

    public static class Profile implements QuarkusTestProfile {
        @Override
        public Map<String, String> getConfigOverrides() {
            return Map.of(
                    "losergrid.cassandra.enabled", "false",
                    "losergrid.cassandra.create-keyspace", "false",
                    "losergrid.cassandra.username", "svc-user",
                    "losergrid.cassandra.password", "svc-pass",
                    "losergrid.cassandra.tls.enabled", "true",
                    "losergrid.cassandra.tls.truststore-path", "/etc/tls/trust.p12",
                    "losergrid.cassandra.tls.truststore-password", "trust-pw",
                    "losergrid.cassandra.tls.keystore-path", "/etc/tls/client.p12",
                    "losergrid.cassandra.tls.keystore-password", "key-pw",
                    "losergrid.cassandra.tls.hostname-verification", "false");
        }
    }

    @Inject
    CassandraConfig config;

    @Test
    void bindsAllCassandraSecurityAndMigrationProperties() {
        assertThat(config.enabled()).isFalse();
        assertThat(config.createKeyspace()).isFalse();
        assertThat(config.username()).contains("svc-user");
        assertThat(config.password()).contains("svc-pass");
        assertThat(config.tls().enabled()).isTrue();
        assertThat(config.tls().truststorePath()).contains("/etc/tls/trust.p12");
        assertThat(config.tls().truststorePassword()).contains("trust-pw");
        assertThat(config.tls().keystorePath()).contains("/etc/tls/client.p12");
        assertThat(config.tls().keystorePassword()).contains("key-pw");
        assertThat(config.tls().hostnameVerification()).isFalse();
    }
}
