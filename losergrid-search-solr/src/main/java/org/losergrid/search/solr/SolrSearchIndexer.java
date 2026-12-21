package org.losergrid.search.solr;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import org.apache.solr.client.solrj.SolrClient;
import org.apache.solr.client.solrj.SolrQuery;
import org.apache.solr.client.solrj.SolrRequest;
import org.apache.solr.client.solrj.SolrServerException;
import org.apache.solr.client.solrj.response.QueryResponse;
import org.apache.solr.client.solrj.util.ClientUtils;
import org.apache.solr.common.SolrDocument;
import org.apache.solr.common.SolrException;
import org.apache.solr.common.SolrInputDocument;
import org.losergrid.search.IndexBatchResult;
import org.losergrid.search.IndexDocument;
import org.losergrid.search.IndexDocumentId;
import org.losergrid.search.SearchIndexer;

/**
 * Apache Solr 9 implementation of {@link SearchIndexer} with POST-based batch version guards.
 */
public final class SolrSearchIndexer implements SearchIndexer {

    private static final int MAX_CONFLICT_RETRIES = 3;

    private final SolrClient solr;
    private final String collection;
    private final SolrDocumentBuilder docBuilder = new SolrDocumentBuilder();

    public SolrSearchIndexer(SolrClient solr, String collection) {
        this.solr = Objects.requireNonNull(solr, "solr");
        this.collection = Objects.requireNonNull(collection, "collection");
    }

    @Override
    public IndexBatchResult upsertBatch(List<IndexDocument> docs, boolean sync) {
        if (docs == null || docs.isEmpty()) {
            return new IndexBatchResult(0, 0, 0);
        }

        // One conditional write per ID. Equal versions can carry refreshed graph edges.
        Map<String, IndexDocument> latest = new LinkedHashMap<>();
        for (IndexDocument doc : docs) {
            latest.merge(SolrDocumentIds.of(doc.id()), doc,
                    (prev, next) -> next.version() >= prev.version() ? next : prev);
        }

        for (int attempt = 0; ; attempt++) {
            Map<String, Version> versions = fetchExistingVersions(latest.keySet());
            List<SolrInputDocument> accepted = new ArrayList<>(latest.size());
            latest.forEach((id, doc) -> {
                Version current = versions.get(id);
                if (current == null || current.entity() <= doc.version()) {
                    SolrInputDocument update = docBuilder.build(doc);
                    // Solr checks this on the leader. -1 requires the ID to still be absent.
                    update.setField("_version_", current == null ? -1L : current.solr());
                    accepted.add(update);
                }
            });

            try {
                if (!accepted.isEmpty()) {
                    solr.add(collection, accepted);
                }
            } catch (SolrException e) {
                if (e.code() != 409 || attempt >= MAX_CONFLICT_RETRIES) {
                    throw e;
                }
                // A prefix may already have succeeded. Recheck the batch against current versions.
                continue;
            } catch (SolrServerException e) {
                throw new IllegalStateException("Solr upsert failed", e);
            } catch (IOException e) {
                throw new UncheckedIOException("Solr upsert failed", e);
            }
            if (sync && !accepted.isEmpty()) {
                commit();
            }
            return new IndexBatchResult(accepted.size(), 0, docs.size() - accepted.size());
        }
    }

    @Override
    public int upsertReindexBatch(List<IndexDocument> docs) {
        if (docs == null || docs.isEmpty()) {
            return 0;
        }
        List<SolrInputDocument> solrDocs = new ArrayList<>(docs.size());
        for (IndexDocument doc : docs) {
            solrDocs.add(docBuilder.build(doc));
        }
        try {
            solr.add(collection, solrDocs);
            return solrDocs.size();
        } catch (SolrServerException e) {
            throw new IllegalStateException("Solr batch add failed", e);
        } catch (IOException e) {
            throw new UncheckedIOException("Solr batch add failed", e);
        }
    }

    @Override
    public int deleteBatch(List<IndexDocumentId> ids, boolean sync) {
        if (ids == null || ids.isEmpty()) {
            return 0;
        }
        List<String> solrIds = ids.stream().map(SolrDocumentIds::of).toList();
        try {
            solr.deleteById(collection, solrIds);
            if (sync) {
                commit();
            }
            return solrIds.size();
        } catch (SolrServerException e) {
            throw new IllegalStateException("Solr delete failed", e);
        } catch (IOException e) {
            throw new UncheckedIOException("Solr delete failed", e);
        }
    }

    @Override
    public void deleteApp(UUID appId) {
        Objects.requireNonNull(appId, "appId");
        try {
            solr.deleteByQuery(collection, "app_id_s:" + ClientUtils.escapeQueryChars(appId.toString()));
        } catch (SolrServerException e) {
            throw new IllegalStateException("Solr deleteApp failed for app " + appId, e);
        } catch (IOException e) {
            throw new UncheckedIOException("Solr deleteApp failed for app " + appId, e);
        }
    }

    @Override
    public void commit() {
        try {
            solr.commit(collection, false, true, true);
        } catch (SolrServerException e) {
            throw new IllegalStateException("Solr commit failed", e);
        } catch (IOException e) {
            throw new UncheckedIOException("Solr commit failed", e);
        }
    }

    private record Version(long entity, long solr) {
    }

    private Map<String, Version> fetchExistingVersions(Iterable<String> ids) {
        // RealTime Get includes uncommitted writes. POST keeps large ID lists out of the URL.
        SolrQuery query = new SolrQuery().setFields("id", "version_l", "_version_");
        query.setRequestHandler("/get");
        query.set("ids", String.join(",", ids));

        try {
            QueryResponse resp = solr.query(collection, query, SolrRequest.METHOD.POST);
            Map<String, Version> versions = new HashMap<>();
            for (SolrDocument doc : resp.getResults()) {
                Number entity = (Number) doc.getFieldValue("version_l");
                Number solrVersion = (Number) doc.getFieldValue("_version_");
                versions.put((String) doc.getFieldValue("id"),
                        new Version(entity.longValue(), solrVersion.longValue()));
            }
            return versions;
        } catch (SolrServerException e) {
            throw new IllegalStateException("Failed to fetch existing Solr versions", e);
        } catch (IOException e) {
            throw new UncheckedIOException("Failed to fetch existing Solr versions", e);
        }
    }
}
