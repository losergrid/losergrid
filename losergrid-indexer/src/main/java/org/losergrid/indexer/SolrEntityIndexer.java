package org.losergrid.indexer;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Collectors;
import org.apache.solr.client.solrj.SolrClient;
import org.apache.solr.client.solrj.SolrQuery;
import org.apache.solr.client.solrj.SolrRequest;
import org.apache.solr.client.solrj.SolrServerException;
import org.apache.solr.client.solrj.response.QueryResponse;
import org.apache.solr.client.solrj.util.ClientUtils;
import org.apache.solr.common.SolrDocument;
import org.apache.solr.common.SolrInputDocument;
import org.losergrid.core.event.EntityEvent;
import org.losergrid.core.index.JsonFlattener;
import org.losergrid.core.model.Entity;
import org.losergrid.storage.cql.EntityRepository;
import org.losergrid.storage.cql.GraphRepository;

/**
 * Hydrates authoritative entities + graph edges from Cassandra and writes version-guarded
 * updates or full app re-indexes to Apache Solr 9.
 */
public final class SolrEntityIndexer {

    public record IndexBatchResult(int upserted, int deleted, int skippedStale) {
    }

    public record ReindexResult(UUID appId, int collections, long indexed, long durationMs) {
    }

    private record EntityKey(UUID appId, UUID entityId) {
    }

    private final SolrClient solr;
    private final String collection;
    private final EntityRepository entities;
    private final GraphRepository graph;
    private final SolrDocumentBuilder docBuilder;

    public SolrEntityIndexer(
            SolrClient solr,
            String collection,
            EntityRepository entities,
            GraphRepository graph,
            JsonFlattener flattener) {
        this.solr = Objects.requireNonNull(solr, "solr");
        this.collection = Objects.requireNonNull(collection, "collection");
        this.entities = Objects.requireNonNull(entities, "entities");
        this.graph = Objects.requireNonNull(graph, "graph");
        this.docBuilder = new SolrDocumentBuilder(flattener);
    }

    /**
     * Upserts documents into Solr, skipping any document whose incoming {@code version_l}
     * is strictly older than the version already indexed in Solr.
     */
    public IndexBatchResult upsertDocumentsWithVersionGuard(List<SolrInputDocument> docs, boolean softCommit) {
        if (docs == null || docs.isEmpty()) {
            return new IndexBatchResult(0, 0, 0);
        }

        Map<String, Long> existingVersions = fetchExistingVersions(docs);
        List<SolrInputDocument> accepted = new ArrayList<>(docs.size());
        int skippedStale = 0;

        for (SolrInputDocument doc : docs) {
            String id = String.valueOf(doc.getFieldValue("id"));
            Object incomingObj = doc.getFieldValue("version_l");
            long incomingVersion = (incomingObj instanceof Number n) ? n.longValue() : 0L;
            Long existingVersion = existingVersions.get(id);
            if (existingVersion != null && existingVersion > incomingVersion) {
                skippedStale++;
            } else {
                accepted.add(doc);
            }
        }

        try {
            if (!accepted.isEmpty()) {
                solr.add(collection, accepted);
                if (softCommit) {
                    solr.commit(collection, false, false, true);
                }
            }
        } catch (SolrServerException e) {
            throw new IllegalStateException("Solr upsert failed", e);
        } catch (IOException e) {
            throw new UncheckedIOException("Solr upsert failed", e);
        }

        return new IndexBatchResult(accepted.size(), 0, skippedStale);
    }

    /**
     * Processes a batch of mutation events, coalescing duplicates and reading the latest state
     * from Cassandra so out-of-order or stale events cannot corrupt Solr.
     */
    public IndexBatchResult indexEvents(List<EntityEvent> events, boolean softCommit) {
        if (events == null || events.isEmpty()) {
            return new IndexBatchResult(0, 0, 0);
        }

        Map<EntityKey, EntityEvent> coalesced = new LinkedHashMap<>();
        for (EntityEvent event : events) {
            EntityKey key = new EntityKey(event.appId(), event.entityId());
            coalesced.merge(key, event, (prev, next) -> next.version() >= prev.version() ? next : prev);
        }

        List<SolrInputDocument> toUpsert = new ArrayList<>();
        List<String> toDelete = new ArrayList<>();

        for (EntityEvent event : coalesced.values()) {
            Optional<Entity> current = entities.findById(event.appId(), event.collection(), event.entityId());
            if (current.isEmpty()) {
                toDelete.add(SolrDocumentIds.of(event.appId(), event.entityId()));
            } else {
                Entity entity = current.get();
                List<String> edgesIn = graph.listIncomingEdgeTokens(event.appId(), entity.uuid());
                List<String> edgesOut = graph.listOutgoingEdgeTokens(event.appId(), entity.uuid());
                toUpsert.add(docBuilder.build(event.appId(), entity, edgesIn, edgesOut));
            }
        }

        IndexBatchResult upsertResult = upsertDocumentsWithVersionGuard(toUpsert, false);
        try {
            if (!toDelete.isEmpty()) {
                solr.deleteById(collection, toDelete);
            }
            if (softCommit && (upsertResult.upserted() > 0 || !toDelete.isEmpty())) {
                solr.commit(collection, false, false, true);
            }
        } catch (SolrServerException e) {
            throw new IllegalStateException("Solr delete/commit failed", e);
        } catch (IOException e) {
            throw new UncheckedIOException("Solr delete/commit failed", e);
        }

        return new IndexBatchResult(upsertResult.upserted(), toDelete.size(), upsertResult.skippedStale());
    }

    /**
     * Wipes an application's Solr documents and rebuilds the index from Cassandra.
     */
    public ReindexResult reindexApp(UUID appId, int batchSize) {
        Objects.requireNonNull(appId, "appId");
        if (batchSize < 1) {
            throw new IllegalArgumentException("batchSize must be >= 1");
        }
        long startedAt = System.currentTimeMillis();

        try {
            solr.deleteByQuery(collection, "app_id_s:" + ClientUtils.escapeQueryChars(appId.toString()));

            List<String> appCollections = entities.listCollections(appId);
            List<SolrInputDocument> batch = new ArrayList<>(batchSize);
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
                    batch.add(docBuilder.build(appId, entity, edgesIn, edgesOut));
                    if (batch.size() >= batchSize) {
                        flushBatch(batch);
                        indexed.addAndGet(batch.size());
                        batch.clear();
                    }
                });
            }

            if (!batch.isEmpty()) {
                flushBatch(batch);
                indexed.addAndGet(batch.size());
                batch.clear();
            }

            solr.commit(collection, false, false, true);
            long elapsed = Math.max(0L, System.currentTimeMillis() - startedAt);
            return new ReindexResult(appId, appCollections.size(), indexed.get(), elapsed);
        } catch (SolrServerException e) {
            throw new IllegalStateException("Solr reindex failed for app " + appId, e);
        } catch (IOException e) {
            throw new UncheckedIOException("Solr reindex failed for app " + appId, e);
        }
    }

    private void flushBatch(List<SolrInputDocument> batch) {
        try {
            solr.add(collection, batch);
        } catch (SolrServerException e) {
            throw new IllegalStateException("Solr batch add failed", e);
        } catch (IOException e) {
            throw new UncheckedIOException("Solr batch add failed", e);
        }
    }

    private Map<String, Long> fetchExistingVersions(List<SolrInputDocument> docs) {
        String idClause = docs.stream()
                .map(d -> ClientUtils.escapeQueryChars(String.valueOf(d.getFieldValue("id"))))
                .collect(Collectors.joining(" OR ", "id:(", ")"));

        SolrQuery query = new SolrQuery(idClause)
                .setFields("id", "version_l")
                .setRows(docs.size());

        try {
            QueryResponse resp = solr.query(collection, query, SolrRequest.METHOD.POST);
            Map<String, Long> versions = new HashMap<>(resp.getResults().size());
            for (SolrDocument doc : resp.getResults()) {
                Object id = doc.getFieldValue("id");
                Object ver = doc.getFieldValue("version_l");
                if (id != null && ver instanceof Number n) {
                    versions.put(id.toString(), n.longValue());
                }
            }
            return versions;
        } catch (SolrServerException e) {
            throw new IllegalStateException("Failed to fetch existing Solr versions", e);
        } catch (IOException e) {
            throw new UncheckedIOException("Failed to fetch existing Solr versions", e);
        }
    }
}
