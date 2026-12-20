package org.losergrid.search.solr;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.stream.Collectors;
import org.apache.solr.client.solrj.SolrClient;
import org.apache.solr.client.solrj.SolrQuery;
import org.apache.solr.client.solrj.SolrRequest;
import org.apache.solr.client.solrj.SolrServerException;
import org.apache.solr.client.solrj.response.QueryResponse;
import org.apache.solr.client.solrj.util.ClientUtils;
import org.apache.solr.common.SolrDocument;
import org.apache.solr.common.SolrInputDocument;
import org.losergrid.search.IndexBatchResult;
import org.losergrid.search.IndexDocument;
import org.losergrid.search.IndexDocumentId;
import org.losergrid.search.SearchIndexer;

/**
 * Apache Solr 9 implementation of {@link SearchIndexer} with POST-based batch version guards.
 */
public final class SolrSearchIndexer implements SearchIndexer {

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

        List<SolrInputDocument> solrDocs = new ArrayList<>(docs.size());
        for (IndexDocument doc : docs) {
            solrDocs.add(docBuilder.build(doc));
        }

        Map<String, Long> existingVersions = fetchExistingVersions(solrDocs);
        List<SolrInputDocument> accepted = new ArrayList<>(solrDocs.size());
        int skippedStale = 0;

        for (SolrInputDocument doc : solrDocs) {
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
                if (sync) {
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
                solr.commit(collection, false, false, true);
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
            solr.commit(collection, false, false, true);
        } catch (SolrServerException e) {
            throw new IllegalStateException("Solr commit failed", e);
        } catch (IOException e) {
            throw new UncheckedIOException("Solr commit failed", e);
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
