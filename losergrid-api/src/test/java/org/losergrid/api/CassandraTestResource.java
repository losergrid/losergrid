package org.losergrid.api;

import io.quarkus.test.common.QuarkusTestResourceLifecycleManager;
import java.net.InetSocketAddress;
import java.time.Duration;
import java.util.Map;
import org.testcontainers.cassandra.CassandraContainer;

/** Starts a single Cassandra 5 container for Quarkus integration tests. */
public class CassandraTestResource implements QuarkusTestResourceLifecycleManager {

    private CassandraContainer cassandra;

    @Override
    public Map<String, String> start() {
        cassandra = new CassandraContainer("cassandra:5.0")
                .withEnv("MAX_HEAP_SIZE", "512M")
                .withEnv("HEAP_NEWSIZE", "128M")
                .withStartupTimeout(Duration.ofMinutes(3));
        cassandra.start();

        InetSocketAddress addr = cassandra.getContactPoint();
        return Map.of(
                "losergrid.cassandra.enabled", "true",
                "losergrid.cassandra.contact-points", addr.getHostString() + ":" + addr.getPort(),
                "losergrid.cassandra.local-datacenter", cassandra.getLocalDatacenter(),
                "losergrid.cassandra.keyspace", "losergrid_it");
    }

    @Override
    public void stop() {
        if (cassandra != null) {
            cassandra.stop();
        }
    }
}
