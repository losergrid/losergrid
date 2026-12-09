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
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.apache.solr.client.solrj.SolrClient;
import org.apache.solr.client.solrj.impl.HttpJdkSolrClient;
import org.jboss.logging.Logger;
import org.losergrid.core.event.ActivityEvent;
import org.losergrid.core.event.EntityEvent;
import org.losergrid.core.exception.BadRequestException;
import org.losergrid.core.index.JsonFlattener;
import org.losergrid.core.model.Entity;
import org.losergrid.indexer.ActivityFanoutWorker;
import org.losergrid.indexer.IndexerWorker;
import org.losergrid.indexer.NatsEventPublisher;
import org.losergrid.indexer.NatsStreams;
import org.losergrid.indexer.SolrEntityIndexer;
import org.losergrid.indexer.Telemetry;

/**
 * Coordinates NATS JetStream publishing, the async Solr indexer worker, and full app re-indexing.
 */
@Startup
@ApplicationScoped
public class IndexingPipeline {

    private static final Logger LOG = Logger.getLogger(IndexingPipeline.class);

    private final CqlStorage storage;
    private final SolrConfig solrConfig;
    private final NatsConfig natsConfig;
    private final ObjectMapper objectMapper;
    private final Telemetry telemetry;

    private SolrClient solrClient;
    private SolrEntityIndexer solrIndexer;
    private Connection natsConnection;
    private NatsEventPublisher natsPublisher;
    private IndexerWorker indexerWorker;
    private ActivityFanoutWorker activityWorker;

    @Inject
    public IndexingPipeline(
            CqlStorage storage,
            SolrConfig solrConfig,
            NatsConfig natsConfig,
            ObjectMapper objectMapper,
            Telemetry telemetry) {
        this.telemetry = telemetry;
        this.storage = storage;
        this.solrConfig = solrConfig;
        this.natsConfig = natsConfig;
        this.objectMapper = objectMapper;
    }

    @PostConstruct
    void init() {
        if (solrConfig.enabled()) {
            this.solrClient = new HttpJdkSolrClient.Builder(solrConfig.url())
                    .withConnectionTimeout(10, TimeUnit.SECONDS)
                    .withRequestTimeout(30, TimeUnit.SECONDS)
                    .build();
            if (storage.isEnabled()) {
                this.solrIndexer = new SolrEntityIndexer(
                        solrClient,
                        solrConfig.collection(),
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

        if (solrIndexer != null && natsConnection != null && natsConfig.indexerEnabled()) {
            this.indexerWorker = new IndexerWorker(natsConnection, solrIndexer, objectMapper, telemetry);
            this.indexerWorker.start();
        }

        if (storage.isEnabled() && natsConnection != null && natsConfig.indexerEnabled()) {
            this.activityWorker = new ActivityFanoutWorker(natsConnection, storage.activityFanout(), objectMapper, telemetry);
            this.activityWorker.start();
        }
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
        if (solrClient != null) {
            try {
                solrClient.close();
            } catch (Exception e) {
                LOG.warn("Error closing Solr client", e);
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

    public SolrEntityIndexer.ReindexResult reindexApp(UUID appId) {
        if (solrIndexer == null) {
            throw new BadRequestException("solr_disabled", "Solr indexing is not enabled");
        }
        return solrIndexer.reindexApp(appId, 100);
    }

    public boolean isSolrEnabled() {
        return solrConfig.enabled();
    }

    public boolean isNatsEnabled() {
        return natsConfig.enabled();
    }

    public SolrClient solrClient() {
        return solrClient;
    }

    public String solrCollection() {
        return solrConfig.collection();
    }

    public Connection natsConnection() {
        return natsConnection;
    }

    private void publishEvent(EntityEvent event, boolean sync) {
        if (natsPublisher != null) {
            natsPublisher.publish(event);
        }
        if (sync && solrIndexer != null) {
            solrIndexer.indexEvents(List.of(event), true);
        }
    }
}
