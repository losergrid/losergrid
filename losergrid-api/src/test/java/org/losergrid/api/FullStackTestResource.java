package org.losergrid.api;

import io.quarkus.test.common.QuarkusTestResourceLifecycleManager;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.apache.solr.client.solrj.SolrClient;
import org.apache.solr.client.solrj.impl.HttpJdkSolrClient;
import org.apache.solr.client.solrj.request.CollectionAdminRequest;
import org.testcontainers.cassandra.CassandraContainer;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.solr.SolrContainer;
import org.testcontainers.utility.MountableFile;

/**
 * Starts Cassandra 5, SolrCloud 9 (with LoserGrid configset), and NATS JetStream for full-stack ITs.
 */
public class FullStackTestResource implements QuarkusTestResourceLifecycleManager {

    private static final String SOLR_COLLECTION = "losergrid";

    private CassandraContainer cassandra;
    private SolrContainer solr;
    private GenericContainer<?> nats;

    @Override
    public Map<String, String> start() {
        cassandra = new CassandraContainer("cassandra:5.0")
                .withEnv("MAX_HEAP_SIZE", "512M")
                .withEnv("HEAP_NEWSIZE", "128M")
                .withStartupTimeout(Duration.ofMinutes(3));

        solr = new SolrContainer("solr:9")
                .withCopyFileToContainer(
                        MountableFile.forHostPath(resolveSolrConfigDir()),
                        "/opt/losergrid-solr/conf")
                .withStartupTimeout(Duration.ofMinutes(3));

        nats = new GenericContainer<>("nats:2-alpine")
                .withCommand("-js", "-m", "8222")
                .withExposedPorts(4222, 8222)
                .waitingFor(Wait.forHttp("/varz").forPort(8222))
                .withStartupTimeout(Duration.ofMinutes(2));

        cassandra.start();
        solr.start();
        nats.start();

        String solrUrl = "http://" + solr.getHost() + ":" + solr.getSolrPort() + "/solr";
        try {
            var upconfig = solr.execInContainer(
                    "solr", "zk", "upconfig",
                    "-n", SOLR_COLLECTION,
                    "-d", "/opt/losergrid-solr/conf",
                    "-z", "localhost:9983");
            if (upconfig.getExitCode() != 0) {
                throw new IllegalStateException("solr zk upconfig failed: " + upconfig.getStderr());
            }
            try (SolrClient client = new HttpJdkSolrClient.Builder(solrUrl)
                    .withConnectionTimeout(10, TimeUnit.SECONDS)
                    .withRequestTimeout(30, TimeUnit.SECONDS)
                    .build()) {
                CollectionAdminRequest.createCollection(SOLR_COLLECTION, SOLR_COLLECTION, 1, 1)
                        .setRouterName("compositeId")
                        .process(client);
            }
        } catch (Exception e) {
            throw new IllegalStateException("Failed to initialize Solr collection for tests", e);
        }

        InetSocketAddress cassandraAddr = cassandra.getContactPoint();
        String natsUrl = "nats://" + nats.getHost() + ":" + nats.getMappedPort(4222);

        return Map.ofEntries(
                Map.entry("losergrid.cassandra.enabled", "true"),
                Map.entry("losergrid.cassandra.contact-points", cassandraAddr.getHostString() + ":" + cassandraAddr.getPort()),
                Map.entry("losergrid.cassandra.local-datacenter", cassandra.getLocalDatacenter()),
                Map.entry("losergrid.cassandra.keyspace", "losergrid_fullstack_it"),
                Map.entry("losergrid.search.enabled", "true"),
                Map.entry("losergrid.search.backend", "solr"),
                Map.entry("losergrid.solr.enabled", "true"),
                Map.entry("losergrid.solr.url", solrUrl),
                Map.entry("losergrid.solr.collection", SOLR_COLLECTION),
                Map.entry("losergrid.nats.enabled", "true"),
                Map.entry("losergrid.nats.url", natsUrl),
                Map.entry("losergrid.nats.indexer-enabled", "true"));
    }

    @Override
    public void stop() {
        if (nats != null) {
            nats.stop();
        }
        if (solr != null) {
            solr.stop();
        }
        if (cassandra != null) {
            cassandra.stop();
        }
    }

    private static Path resolveSolrConfigDir() {
        Path nested = Path.of("../solr/configset/losergrid/conf");
        if (Files.isDirectory(nested)) {
            return nested.toAbsolutePath().normalize();
        }
        return Path.of("solr/configset/losergrid/conf").toAbsolutePath().normalize();
    }
}
