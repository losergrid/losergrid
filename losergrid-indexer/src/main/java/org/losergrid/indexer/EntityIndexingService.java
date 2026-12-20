package org.losergrid.indexer;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import org.losergrid.core.event.EntityEvent;
import org.losergrid.core.index.JsonFlattener;
import org.losergrid.core.model.Entity;
import org.losergrid.search.IndexBatchResult;
import org.losergrid.search.IndexDocument;
import org.losergrid.search.IndexDocumentId;
import org.losergrid.search.ReindexResult;
import org.losergrid.search.SearchIndexer;
import org.losergrid.storage.cql.EntityRepository;
import org.losergrid.storage.cql.GraphRepository;

/**
 * Engine-neutral indexing service that hydrates authoritative entities and graph edges from
 * Cassandra, flattens JSON properties, and writes batches or full application re-indexes through
 * {@link SearchIndexer}.
 */
public final class EntityIndexingService {

    private record EntityKey(UUID appId, UUID entityId) {
    }

    private final SearchIndexer searchIndexer;
    private final EntityRepository entities;
    private final GraphRepository graph;
    private final JsonFlattener flattener;

    public EntityIndexingService(
            SearchIndexer searchIndexer,
            EntityRepository entities,
            GraphRepository graph,
            JsonFlattener flattener) {
        this.searchIndexer = Objects.requireNonNull(searchIndexer, "searchIndexer");
        this.entities = Objects.requireNonNull(entities, "entities");
        this.graph = Objects.requireNonNull(graph, "graph");
        this.flattener = Objects.requireNonNull(flattener, "flattener");
    }

    /**
     * Builds an {@link IndexDocument} from a canonical entity and its graph edges.
     */
    public IndexDocument toDocument(UUID appId, Entity entity, List<String> edgesIn, List<String> edgesOut) {
        Objects.requireNonNull(appId, "appId");
        Objects.requireNonNull(entity, "entity");
        return IndexDocument.fromEntity(
                appId,
                entity,
                flattener.flatten(entity.properties()),
                edgesIn,
                edgesOut);
    }

    /**
     * Processes a batch of mutation events, coalescing duplicates and reading the latest state
     * from Cassandra so out-of-order or stale events cannot corrupt the search index.
     */
    public IndexBatchResult indexEvents(List<EntityEvent> events, boolean sync) {
        if (events == null || events.isEmpty()) {
            return new IndexBatchResult(0, 0, 0);
        }

        Map<EntityKey, EntityEvent> coalesced = new LinkedHashMap<>();
        for (EntityEvent event : events) {
            EntityKey key = new EntityKey(event.appId(), event.entityId());
            coalesced.merge(key, event, (prev, next) -> next.version() >= prev.version() ? next : prev);
        }

        List<IndexDocument> toUpsert = new ArrayList<>();
        List<IndexDocumentId> toDelete = new ArrayList<>();

        for (EntityEvent event : coalesced.values()) {
            Optional<Entity> current = entities.findById(event.appId(), event.collection(), event.entityId());
            if (current.isEmpty()) {
                toDelete.add(new IndexDocumentId(event.appId(), event.entityId()));
            } else {
                Entity entity = current.get();
                List<String> edgesIn = graph.listIncomingEdgeTokens(event.appId(), entity.uuid());
                List<String> edgesOut = graph.listOutgoingEdgeTokens(event.appId(), entity.uuid());
                toUpsert.add(toDocument(event.appId(), entity, edgesIn, edgesOut));
            }
        }

        IndexBatchResult upsertResult = searchIndexer.upsertBatch(toUpsert, false);
        int deleted = searchIndexer.deleteBatch(toDelete, false);
        if (sync && (upsertResult.upserted() > 0 || deleted > 0)) {
            searchIndexer.commit();
        }

        return new IndexBatchResult(upsertResult.upserted(), deleted, upsertResult.skippedStale());
    }

    /**
     * Wipes an application's search documents and rebuilds the index from Cassandra.
     */
    public ReindexResult reindexApp(UUID appId, int batchSize) {
        Objects.requireNonNull(appId, "appId");
        if (batchSize < 1) {
            throw new IllegalArgumentException("batchSize must be >= 1");
        }
        long startedAt = System.currentTimeMillis();

        searchIndexer.deleteApp(appId);

        List<String> appCollections = entities.listCollections(appId);
        List<IndexDocument> batch = new ArrayList<>(batchSize);
        AtomicLong indexed = new AtomicLong();

        for (String col : appCollections) {
            entities.streamCollectionIds(appId, col, entityId -> {
                Optional<Entity> loaded = entities.findById(appId, col, entityId);
                if (loaded.isEmpty()) {
                    return;
                }
                Entity entity = loaded.get();
                List<String> edgesIn = graph.listIncomingEdgeTokens(appId, entity.uuid());
                List<String> edgesOut = graph.listOutgoingEdgeTokens(appId, entity.uuid());
                batch.add(toDocument(appId, entity, edgesIn, edgesOut));
                if (batch.size() >= batchSize) {
                    indexed.addAndGet(searchIndexer.upsertReindexBatch(batch));
                    batch.clear();
                }
            });
        }

        if (!batch.isEmpty()) {
            indexed.addAndGet(searchIndexer.upsertReindexBatch(batch));
            batch.clear();
        }

        searchIndexer.commit();
        long elapsed = Math.max(0L, System.currentTimeMillis() - startedAt);
        return new ReindexResult(appId, appCollections.size(), indexed.get(), elapsed);
    }
}
