package org.losergrid.api.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.nats.client.Connection;
import io.nats.client.Nats;
import io.quarkus.runtime.Startup;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import org.jboss.logging.Logger;
import org.losergrid.core.event.ActivityEvent;
import org.losergrid.core.event.EntityEvent;
import org.losergrid.core.exception.BadRequestException;
import org.losergrid.core.index.JsonFlattener;
import org.losergrid.core.model.Entity;
import org.losergrid.indexer.ActivityFanoutWorker;
import org.losergrid.indexer.EntityIndexingService;
import org.losergrid.indexer.IndexerWorker;
import org.losergrid.indexer.NatsEventPublisher;
import org.losergrid.indexer.NatsStreams;
import org.losergrid.indexer.Telemetry;
import org.losergrid.search.ReindexResult;
import org.losergrid.search.SearchBackend;
import org.losergrid.search.opensearch.OpenSearchSearchBackend;
import org.losergrid.search.solr.SolrSearchBackend;

/**
 * Coordinates NATS JetStream publishing, the async search indexer worker, and full app re-indexing.
 */
@Startup
@ApplicationScoped
public class IndexingPipeline {

    private static final Logger LOG = Logger.getLogger(IndexingPipeline.class);

    private final CqlStorage storage;
    private final SearchConfig searchConfig;
    private final SolrConfig solrConfig;
    private final OpenSearchConfig openSearchConfig;
    private final NatsConfig natsConfig;
    private final ObjectMapper objectMapper;
    private final Telemetry telemetry;

    private SearchBackend searchBackend;
    private EntityIndexingService indexingService;
    private Connection natsConnection;
    private NatsEventPublisher natsPublisher;
    private IndexerWorker indexerWorker;
    private ActivityFanoutWorker activityWorker;

    @Inject
    public IndexingPipeline(
            CqlStorage storage,
            SearchConfig searchConfig,
            SolrConfig solrConfig,
            OpenSearchConfig openSearchConfig,
            NatsConfig natsConfig,
            ObjectMapper objectMapper,
            Telemetry telemetry) {
        this.telemetry = telemetry;
        this.storage = storage;
        this.searchConfig = searchConfig;
        this.solrConfig = solrConfig;
        this.openSearchConfig = openSearchConfig;
        this.natsConfig = natsConfig;
        this.objectMapper = objectMapper;
    }

    @PostConstruct
    void init() {
        if (isSearchConfiguredEnabled()) {
            this.searchBackend = createSearchBackend();
            if (storage.isEnabled()) {
                this.indexingService = new EntityIndexingService(
                        searchBackend.indexer(),
                        storage.entities(),
                        storage.graph(),
                        new JsonFlattener());
            }
        }

        if (natsConfig.enabled()) {
            try {
                this.natsConnection = Nats.connect(natsConfig.url());
                NatsStreams.ensureStreams(natsConnection.jetStreamManagement());
                this.natsPublisher = new NatsEventPublisher(natsConnection.jetStream(), objectMapper, telemetry);
            } catch (Exception e) {
                throw new IllegalStateException("Failed to initialize NATS JetStream connection", e);
            }
        }

        if (indexingService != null && natsConnection != null && natsConfig.indexerEnabled()) {
            this.indexerWorker = new IndexerWorker(natsConnection, indexingService, objectMapper, telemetry);
            this.indexerWorker.start();
        }

        if (storage.isEnabled() && natsConnection != null && natsConfig.indexerEnabled()) {
            this.activityWorker = new ActivityFanoutWorker(natsConnection, storage.activityFanout(), objectMapper, telemetry);
            this.activityWorker.start();
        }
    }

    private boolean isSearchConfiguredEnabled() {
        if (!searchConfig.enabled()) {
            return false;
        }
        String backend = normalizedBackend();
        if (SolrSearchBackend.BACKEND_NAME.equals(backend)) {
            return solrConfig.enabled();
        }
        if (OpenSearchSearchBackend.BACKEND_NAME.equals(backend)) {
            return openSearchConfig.enabled();
        }
        return true;
    }

    private SearchBackend createSearchBackend() {
        String backend = normalizedBackend();
        return switch (backend) {
            case SolrSearchBackend.BACKEND_NAME ->
                    SolrSearchBackend.connect(solrConfig.url(), solrConfig.collection());
            case OpenSearchSearchBackend.BACKEND_NAME ->
                    OpenSearchSearchBackend.connect(
                            openSearchConfig.url(),
                            openSearchConfig.index(),
                            openSearchConfig.username().orElse(null),
                            openSearchConfig.password().orElse(null),
                            openSearchConfig.pitKeepAlive(),
                            openSearchConfig.maxFieldsPerApp(),
                            objectMapper);
            default -> throw new IllegalStateException("Unsupported losergrid.search.backend: " + backend);
        };
    }

    private String normalizedBackend() {
        return searchConfig.backend() == null
                ? OpenSearchSearchBackend.BACKEND_NAME
                : searchConfig.backend().trim().toLowerCase(Locale.ROOT);
    }

    @PreDestroy
    void close() {
        if (activityWorker != null) {
            try {
                activityWorker.close();
            } catch (Exception e) {
                LOG.warn("Error closing activity fan-out worker", e);
            }
        }
        if (indexerWorker != null) {
            try {
                indexerWorker.close();
            } catch (Exception e) {
                LOG.warn("Error closing indexer worker", e);
            }
        }
        if (natsConnection != null) {
            try {
                natsConnection.close();
            } catch (Exception e) {
                LOG.warn("Error closing NATS connection", e);
            }
        }
        if (searchBackend != null) {
            try {
                searchBackend.close();
            } catch (Exception e) {
                LOG.warn("Error closing search backend", e);
            }
        }
    }

    public void publishUpsert(UUID appId, String collection, UUID entityId, long version, boolean sync) {
        publishEvent(new EntityEvent(EntityEvent.Type.ENTITY_UPSERTED, appId, collection, entityId, version), sync);
    }

    public void publishDelete(UUID appId, String collection, UUID entityId, long version, boolean sync) {
        publishEvent(new EntityEvent(EntityEvent.Type.ENTITY_DELETED, appId, collection, entityId, version), sync);
    }

    public void publishEdgeMutated(UUID appId, Entity src, Entity dst) {
        if (natsPublisher == null) {
            return;
        }
        natsPublisher.publish(new EntityEvent(
                EntityEvent.Type.EDGE_MUTATED, appId, dst.collection(), dst.uuid(), dst.version()));
        natsPublisher.publish(new EntityEvent(
                EntityEvent.Type.EDGE_MUTATED, appId, src.collection(), src.uuid(), src.version()));
    }

    /**
     * Asks the fan-out consumer to write feed rows for an activity's audience.
     *
     * @return {@code true} if the event was published; {@code false} if NATS is disabled or the
     *         publish failed, in which case the caller must fan out itself
     */
    public boolean publishActivity(ActivityEvent event) {
        if (natsPublisher == null) {
            return false;
        }
        try {
            natsPublisher.publish(event);
            return true;
        } catch (RuntimeException e) {
            LOG.warnf(e, "Could not publish activity fan-out event %s", event);
            return false;
        }
    }

    public ReindexResult reindexApp(UUID appId) {
        if (indexingService == null) {
            throw new BadRequestException("search_disabled", "Search indexing is not enabled");
        }
        return indexingService.reindexApp(appId, 100);
    }

    public boolean isSearchEnabled() {
        return isSearchConfiguredEnabled();
    }

    public SearchBackend searchBackend() {
        return searchBackend;
    }

    public boolean isNatsEnabled() {
        return natsConfig.enabled();
    }

    public Connection natsConnection() {
        return natsConnection;
    }

    private void publishEvent(EntityEvent event, boolean sync) {
        if (natsPublisher != null) {
            natsPublisher.publish(event);
        }
        if (sync && indexingService != null) {
            indexingService.indexEvents(List.of(event), true);
        }
    }
}
