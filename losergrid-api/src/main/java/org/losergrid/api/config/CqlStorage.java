package org.losergrid.api.config;

import com.datastax.oss.driver.api.core.CqlSession;
import com.datastax.oss.driver.api.core.CqlSessionBuilder;
import com.datastax.oss.driver.api.core.config.DefaultDriverOption;
import com.datastax.oss.driver.api.core.config.DriverConfigLoader;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.quarkus.runtime.Startup;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.net.InetSocketAddress;
import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.jboss.logging.Logger;
import org.losergrid.indexer.Telemetry;
import org.losergrid.storage.cql.ActivityFanout;
import org.losergrid.storage.cql.AuthRepository;
import org.losergrid.storage.cql.CounterRepository;
import org.losergrid.storage.cql.EntityRepository;
import org.losergrid.storage.cql.FeedRepository;
import org.losergrid.storage.cql.GraphRepository;
import org.losergrid.storage.cql.RbacRepository;
import org.losergrid.storage.cql.SchemaMigrator;
import org.losergrid.storage.cql.TenantRepository;

/**
 * Manages the shared Cassandra {@link CqlSession}, startup schema migrations, and repositories.
 */
@Startup
@ApplicationScoped
public class CqlStorage {

    private static final Logger LOG = Logger.getLogger(CqlStorage.class);

    private final CassandraConfig config;
    private final ObjectMapper objectMapper;
    private final Telemetry telemetry;
    private final ExecutorService cleanupExecutor = Executors.newVirtualThreadPerTaskExecutor();
    private final Set<CompletableFuture<Void>> pendingCleanups = ConcurrentHashMap.newKeySet();

    private CqlSession session;
    private TenantRepository tenantRepository;
    private EntityRepository entityRepository;
    private GraphRepository graphRepository;
    private AuthRepository authRepository;
    private RbacRepository rbacRepository;
    private FeedRepository feedRepository;
    private ActivityFanout activityFanout;
    private CounterRepository counterRepository;

    @Inject
    public CqlStorage(CassandraConfig config, ObjectMapper objectMapper, Telemetry telemetry) {
        this.config = config;
        this.objectMapper = objectMapper;
        this.telemetry = telemetry;
    }

    @PostConstruct
    void init() {
        if (!config.enabled()) {
            return;
        }

        CassandraClientConfig.ResolvedSecurity security = CassandraClientConfig.validateAndBuild(config);

        DriverConfigLoader loader = DriverConfigLoader.programmaticBuilder()
                .withDuration(DefaultDriverOption.REQUEST_TIMEOUT, Duration.ofSeconds(10))
                .withDuration(DefaultDriverOption.CONNECTION_INIT_QUERY_TIMEOUT, Duration.ofSeconds(10))
                .withDuration(DefaultDriverOption.METADATA_SCHEMA_REQUEST_TIMEOUT, Duration.ofSeconds(10))
                // Driver metrics -> Micrometer. Exposed as losergrid_session_cql_requests_seconds{session=...}.
                .withString(DefaultDriverOption.METRICS_FACTORY_CLASS, "MicrometerMetricsFactory")
                .withString(DefaultDriverOption.METRICS_ID_GENERATOR_CLASS, "TaggingMetricIdGenerator")
                .withString(DefaultDriverOption.METRICS_ID_GENERATOR_PREFIX, "losergrid")
                .withStringList(DefaultDriverOption.METRICS_SESSION_ENABLED, List.of("cql-requests"))
                .withBoolean(DefaultDriverOption.METRICS_GENERATE_AGGREGABLE_HISTOGRAMS, true)
                .withDuration(DefaultDriverOption.METRICS_SESSION_CQL_REQUESTS_LOWEST, Duration.ofMillis(1))
                .withDuration(DefaultDriverOption.METRICS_SESSION_CQL_REQUESTS_HIGHEST, Duration.ofSeconds(12))
                .withInt(DefaultDriverOption.METRICS_SESSION_CQL_REQUESTS_DIGITS, 2)
                .withDoubleList(DefaultDriverOption.METRICS_SESSION_CQL_REQUESTS_PUBLISH_PERCENTILES,
                        List.of(0.5, 0.99))
                .build();

        CqlSessionBuilder builder = CqlSession.builder()
                .withConfigLoader(loader)
                .withMetricRegistry(telemetry.registry())
                .withLocalDatacenter(config.localDatacenter());

        security.credentials().ifPresent(creds -> builder.withAuthCredentials(creds.username(), creds.password()));
        security.sslEngineFactory().ifPresent(builder::withSslEngineFactory);

        for (String entry : config.contactPoints().split(",")) {
            String trimmed = entry.trim();
            if (!trimmed.isEmpty()) {
                builder.addContactPoint(parseContactPoint(trimmed));
            }
        }

        this.session = TracedCqlSession.wrap(builder.build(), telemetry);
        if (config.migrateOnStartup()) {
            new SchemaMigrator(session).migrate(
                    config.keyspace(), config.replication(), config.createKeyspace());
        }
        this.tenantRepository = new TenantRepository(session, config.keyspace());
        this.entityRepository = new EntityRepository(session, config.keyspace(), objectMapper);
        this.graphRepository = new GraphRepository(session, config.keyspace(), entityRepository);
        this.authRepository = new AuthRepository(session, config.keyspace());
        this.rbacRepository = new RbacRepository(session, config.keyspace());
        this.feedRepository = new FeedRepository(session, config.keyspace(), entityRepository);
        this.activityFanout = new ActivityFanout(feedRepository, graphRepository, rbacRepository);
        this.counterRepository = new CounterRepository(session, config.keyspace());
    }

    @PreDestroy
    void close() {
        cleanupExecutor.shutdown();
        try {
            if (!cleanupExecutor.awaitTermination(5, TimeUnit.SECONDS)) {
                cleanupExecutor.shutdownNow();
            }
        } catch (InterruptedException e) {
            cleanupExecutor.shutdownNow();
            Thread.currentThread().interrupt();
        }
        if (session != null) {
            session.close();
        }
    }

    public boolean isEnabled() {
        return config.enabled();
    }

    public CqlSession session() {
        ensureEnabled();
        return session;
    }

    public String keyspace() {
        return config.keyspace();
    }

    public TenantRepository tenants() {
        ensureEnabled();
        return tenantRepository;
    }

    public EntityRepository entities() {
        ensureEnabled();
        return entityRepository;
    }

    public GraphRepository graph() {
        ensureEnabled();
        return graphRepository;
    }

    public AuthRepository auth() {
        ensureEnabled();
        return authRepository;
    }

    public RbacRepository rbac() {
        ensureEnabled();
        return rbacRepository;
    }

    public FeedRepository feeds() {
        ensureEnabled();
        return feedRepository;
    }

    public ActivityFanout activityFanout() {
        ensureEnabled();
        return activityFanout;
    }

    public CounterRepository counters() {
        ensureEnabled();
        return counterRepository;
    }

    /** Schedules asynchronous cascade cleanup of incident graph edges after an entity delete. */
    public CompletableFuture<Void> scheduleEdgeCleanup(UUID appId, UUID entityId) {
        ensureEnabled();
        CompletableFuture<Void> tracked = new CompletableFuture<>();
        pendingCleanups.add(tracked);
        tracked.whenComplete((ignored, err) -> pendingCleanups.remove(tracked));
        try {
            cleanupExecutor.execute(() -> {
                try {
                    graphRepository.deleteIncidentEdges(appId, entityId);
                    tracked.complete(null);
                } catch (Throwable t) {
                    LOG.errorf(t, "Failed to cascade-clean graph edges for entity %s in app %s",
                            entityId, appId);
                    tracked.completeExceptionally(t);
                }
            });
        } catch (RuntimeException e) {
            pendingCleanups.remove(tracked);
            tracked.completeExceptionally(e);
        }
        return tracked;
    }

    /** Waits for all currently scheduled edge cleanup tasks to finish. */
    public void awaitPendingCleanups() {
        CompletableFuture<?>[] futures = pendingCleanups.toArray(CompletableFuture[]::new);
        if (futures.length > 0) {
            CompletableFuture.allOf(futures).join();
        }
    }

    private void ensureEnabled() {
        if (!config.enabled() || session == null) {
            throw new IllegalStateException("Cassandra storage is disabled");
        }
    }

    private static InetSocketAddress parseContactPoint(String raw) {
        int colon = raw.lastIndexOf(':');
        if (colon <= 0 || colon == raw.length() - 1) {
            return new InetSocketAddress(raw, 9042);
        }
        String host = raw.substring(0, colon);
        int port = Integer.parseInt(raw.substring(colon + 1));
        return new InetSocketAddress(host, port);
    }
}
