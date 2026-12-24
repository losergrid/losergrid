package org.losergrid.tck;

import java.io.IOException;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.extension.BeforeAllCallback;
import org.junit.jupiter.api.extension.ExtensionContext;
import org.testcontainers.cassandra.CassandraContainer;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.solr.SolrContainer;
import org.testcontainers.utility.MountableFile;

/**
 * Provides the server under test, once per JVM.
 *
 * <p>With {@code -Dlosergrid.tck.base-url=http://host:port} the suite targets that server and
 * logs in with {@code losergrid.tck.superuser} / {@code losergrid.tck.superuser-password}.
 * Otherwise it starts Cassandra 5, the configured search backend ({@code opensearch} by default,
 * or {@code solr} with {@code -Dlosergrid.tck.search-backend=solr} / {@code -Psolr-tck}), NATS
 * JetStream and RustFS in containers and launches the packaged {@code losergrid-api} jar against
 * them with its production config.
 */
public final class LoserGridServer implements BeforeAllCallback, ExtensionContext.Store.CloseableResource {

    static final String SUPERUSER = System.getProperty("losergrid.tck.superuser", "superuser");
    static final String SUPERUSER_PASSWORD = System.getProperty("losergrid.tck.superuser-password", "tck-superuser-pw");

    private static final String OPENSEARCH_IMAGE = "opensearchproject/opensearch:2.19.1";
    private static final String SOLR_COLLECTION = "losergrid";
    private static final String S3_KEY = "losergrid";
    private static final String S3_SECRET = "losergrid-tck-secret";

    private static volatile String baseUrl;

    private final List<GenericContainer<?>> containers = new ArrayList<>();
    private Process server;

    /** Base URL of the server under test, without a trailing slash. */
    static String baseUrl() {
        return baseUrl;
    }

    @Override
    public void beforeAll(ExtensionContext context) throws Exception {
        synchronized (LoserGridServer.class) {
            if (baseUrl != null) {
                return;
            }
            String external = System.getProperty("losergrid.tck.base-url");
            if (external != null && !external.isBlank()) {
                baseUrl = external.replaceAll("/+$", "");
                return;
            }
            LoserGridServer instance = new LoserGridServer();
            context.getRoot().getStore(ExtensionContext.Namespace.GLOBAL)
                    .put(LoserGridServer.class.getName(), instance);
            baseUrl = instance.start();
        }
    }

    private String start() throws Exception {
        Path jar = Path.of(System.getProperty("losergrid.tck.server-jar",
                "../losergrid-api/target/quarkus-app/quarkus-run.jar")).toAbsolutePath().normalize();
        if (!Files.isRegularFile(jar)) {
            throw new IllegalStateException("Server jar not found: " + jar + ". Run 'mvn package' first.");
        }
        String searchBackend = System.getProperty("losergrid.tck.search-backend", "opensearch")
                .trim().toLowerCase(Locale.ROOT);
        if (!"opensearch".equals(searchBackend) && !"solr".equals(searchBackend)) {
            throw new IllegalArgumentException(
                    "Unsupported losergrid.tck.search-backend: " + searchBackend + " (expected opensearch or solr)");
        }

        CassandraContainer cassandra = new CassandraContainer("cassandra:5.0")
                .withEnv("MAX_HEAP_SIZE", "512M")
                .withEnv("HEAP_NEWSIZE", "128M")
                .withStartupTimeout(Duration.ofMinutes(3));
        GenericContainer<?> opensearch = null;
        SolrContainer solr = null;
        GenericContainer<?> searchContainer;
        if ("solr".equals(searchBackend)) {
            Path solrConf = Path.of(System.getProperty("losergrid.tck.solr-conf",
                    "../solr/configset/losergrid/conf")).toAbsolutePath().normalize();
            solr = new SolrContainer("solr:9")
                    .withCopyFileToContainer(MountableFile.forHostPath(solrConf), "/opt/losergrid-solr/conf")
                    .withStartupTimeout(Duration.ofMinutes(3));
            searchContainer = solr;
        } else {
            opensearch = new GenericContainer<>(OPENSEARCH_IMAGE)
                    .withEnv("discovery.type", "single-node")
                    .withEnv("DISABLE_SECURITY_PLUGIN", "true")
                    .withEnv("OPENSEARCH_JAVA_OPTS", "-Xms512m -Xmx512m")
                    .withExposedPorts(9200)
                    .waitingFor(Wait.forHttp("/_cluster/health").forPort(9200).forStatusCode(200))
                    .withStartupTimeout(Duration.ofMinutes(3));
            searchContainer = opensearch;
        }
        GenericContainer<?> nats = new GenericContainer<>("nats:2-alpine")
                .withCommand("-js", "-m", "8222")
                .withExposedPorts(4222, 8222)
                .waitingFor(Wait.forHttp("/varz").forPort(8222))
                .withStartupTimeout(Duration.ofMinutes(2));
        GenericContainer<?> rustfs = new GenericContainer<>("rustfs/rustfs:latest")
                .withEnv("RUSTFS_VOLUMES", "/data")
                .withEnv("RUSTFS_ADDRESS", "0.0.0.0:9000")
                .withEnv("RUSTFS_ACCESS_KEY", S3_KEY)
                .withEnv("RUSTFS_SECRET_KEY", S3_SECRET)
                .withEnv("RUSTFS_CONSOLE_ENABLE", "false")
                .withExposedPorts(9000)
                .waitingFor(Wait.forListeningPort())
                .withStartupTimeout(Duration.ofMinutes(2));
        containers.addAll(List.of(cassandra, searchContainer, nats, rustfs));
        containers.parallelStream().forEach(GenericContainer::start);

        HttpClient http = HttpClient.newHttpClient();
        List<String> searchArgs = new ArrayList<>();
        searchArgs.add("-Dlosergrid.search.backend=" + searchBackend);
        if ("solr".equals(searchBackend)) {
            String solrUrl = "http://" + solr.getHost() + ":" + solr.getSolrPort() + "/solr";
            var upconfig = solr.execInContainer("solr", "zk", "upconfig", "-n", SOLR_COLLECTION,
                    "-d", "/opt/losergrid-solr/conf", "-z", "localhost:9983");
            if (upconfig.getExitCode() != 0) {
                throw new IllegalStateException("solr zk upconfig failed: " + upconfig.getStderr());
            }
            HttpResponse<String> created = http.send(HttpRequest.newBuilder(URI.create(solrUrl
                            + "/admin/collections?action=CREATE&name=" + SOLR_COLLECTION
                            + "&collection.configName=" + SOLR_COLLECTION
                            + "&numShards=1&replicationFactor=1&router.name=compositeId")).build(),
                    HttpResponse.BodyHandlers.ofString());
            if (created.statusCode() != 200) {
                throw new IllegalStateException("Solr collection create failed: " + created.body());
            }
            searchArgs.add("-Dlosergrid.solr.url=" + solrUrl);
            searchArgs.add("-Dlosergrid.solr.collection=" + SOLR_COLLECTION);
        } else {
            String openSearchUrl = "http://" + opensearch.getHost() + ":" + opensearch.getMappedPort(9200);
            searchArgs.add("-Dlosergrid.opensearch.url=" + openSearchUrl);
        }

        int port = freePort();
        String java = ProcessHandle.current().info().command().orElse("java");
        var addr = cassandra.getContactPoint();
        List<String> cmd = new ArrayList<>(List.of(
                java,
                "-Dquarkus.http.port=" + port,
                "-Dlosergrid.cassandra.contact-points=" + addr.getHostString() + ":" + addr.getPort(),
                "-Dlosergrid.cassandra.local-datacenter=" + cassandra.getLocalDatacenter(),
                "-Dlosergrid.cassandra.keyspace=losergrid_tck",
                "-Dlosergrid.nats.url=nats://" + nats.getHost() + ":" + nats.getMappedPort(4222),
                "-Dlosergrid.s3.endpoint=http://" + rustfs.getHost() + ":" + rustfs.getMappedPort(9000),
                "-Dlosergrid.s3.bucket=losergrid-tck",
                "-Dlosergrid.s3.access-key=" + S3_KEY,
                "-Dlosergrid.s3.secret-key=" + S3_SECRET,
                "-Dlosergrid.auth.superuser.username=" + SUPERUSER,
                "-Dlosergrid.auth.superuser.password=" + SUPERUSER_PASSWORD,
                // Cheap Argon2id and no permission cache keep the suite fast and deterministic.
                "-Dlosergrid.auth.password-hash.memory-kib=1024",
                "-Dlosergrid.auth.password-hash.iterations=1",
                "-Dlosergrid.auth.permission-cache-ttl=PT0S",
                // The suite logs in from one address, so only the per-identity failure limit is
                // low (see RateLimitTckIT); the other limits are raised out of the way.
                "-Dlosergrid.auth.rate-limit.window=PT6S",
                "-Dlosergrid.auth.rate-limit.ip.max-attempts=1000000",
                "-Dlosergrid.auth.rate-limit.ip.max-failures=1000000",
                "-Dlosergrid.auth.rate-limit.identity.max-attempts=1000000",
                "-Dlosergrid.auth.rate-limit.identity.max-failures=5"));
        cmd.addAll(searchArgs);
        cmd.addAll(List.of("-jar", jar.toString()));
        Path log = Path.of(System.getProperty("losergrid.tck.server-log", "target/tck-server.log"));
        Files.createDirectories(log.toAbsolutePath().getParent());
        server = new ProcessBuilder(cmd)
                .redirectErrorStream(true)
                .redirectOutput(log.toFile())
                .start();

        String url = "http://localhost:" + port;
        awaitReady(http, url, log);
        return url;
    }

    private void awaitReady(HttpClient http, String url, Path log) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.MINUTES.toNanos(3);
        while (System.nanoTime() < deadline) {
            if (!server.isAlive()) {
                throw new IllegalStateException("Server exited with " + server.exitValue() + "; see " + log);
            }
            try {
                HttpResponse<Void> resp = http.send(HttpRequest.newBuilder(URI.create(url + "/q/health/ready"))
                        .timeout(Duration.ofSeconds(5)).build(), HttpResponse.BodyHandlers.discarding());
                if (resp.statusCode() == 200) {
                    return;
                }
            } catch (IOException notYet) {
                // keep polling
            }
            Thread.sleep(500);
        }
        throw new IllegalStateException("Server did not become ready; see " + log);
    }

    @Override
    public void close() {
        if (server != null) {
            server.destroy();
            try {
                if (!server.waitFor(20, TimeUnit.SECONDS)) {
                    server.destroyForcibly();
                }
            } catch (InterruptedException e) {
                server.destroyForcibly();
                Thread.currentThread().interrupt();
            }
        }
        containers.forEach(GenericContainer::stop);
    }

    private static int freePort() throws IOException {
        try (ServerSocket s = new ServerSocket(0)) {
            s.setReuseAddress(true);
            return s.getLocalPort();
        }
    }
}
