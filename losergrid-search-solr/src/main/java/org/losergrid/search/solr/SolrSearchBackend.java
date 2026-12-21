package org.losergrid.search.solr;

import java.io.IOException;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.TimeUnit;
import org.apache.solr.client.solrj.SolrClient;
import org.apache.solr.client.solrj.impl.HttpJdkSolrClient;
import org.apache.solr.client.solrj.response.SolrPingResponse;
import org.losergrid.search.SearchBackend;
import org.losergrid.search.SearchHealth;
import org.losergrid.search.SearchIndexer;
import org.losergrid.search.SearchQueryEngine;

/**
 * Apache Solr 9 implementation of {@link SearchBackend}.
 */
public final class SolrSearchBackend implements SearchBackend {

    public static final String BACKEND_NAME = "solr";

    private final SolrClient solr;
    private final String collection;
    private final boolean ownsClient;
    private final SolrSearchIndexer indexer;
    private final SolrSearchQueryEngine queryEngine;

    public SolrSearchBackend(SolrClient solr, String collection) {
        this(solr, collection, false);
    }

    private SolrSearchBackend(SolrClient solr, String collection, boolean ownsClient) {
        this.solr = Objects.requireNonNull(solr, "solr");
        this.collection = Objects.requireNonNull(collection, "collection");
        this.ownsClient = ownsClient;
        this.indexer = new SolrSearchIndexer(solr, collection);
        this.queryEngine = new SolrSearchQueryEngine(solr, collection);
    }

    public static SolrSearchBackend connect(String url, String collection) {
        Objects.requireNonNull(url, "url");
        Objects.requireNonNull(collection, "collection");
        SolrClient client = new HttpJdkSolrClient.Builder(url)
                .withConnectionTimeout(10, TimeUnit.SECONDS)
                .withRequestTimeout(30, TimeUnit.SECONDS)
                .build();
        return new SolrSearchBackend(client, collection, true);
    }

    @Override
    public String name() {
        return BACKEND_NAME;
    }

    @Override
    public SearchIndexer indexer() {
        return indexer;
    }

    @Override
    public SearchQueryEngine queryEngine() {
        return queryEngine;
    }

    @Override
    public SearchHealth health() {
        try {
            SolrPingResponse ping = solr.ping(collection);
            if (ping.getStatus() == 0) {
                return SearchHealth.up(BACKEND_NAME, Map.of("collection", collection));
            }
            return SearchHealth.down(BACKEND_NAME, Map.of(
                    "collection", collection,
                    "status", Integer.toString(ping.getStatus())));
        } catch (Exception e) {
            return SearchHealth.down(BACKEND_NAME, Map.of(
                    "collection", collection,
                    "error", e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName()));
        }
    }

    @Override
    public void close() {
        if (ownsClient) {
            try {
                solr.close();
            } catch (IOException ignored) {
                // Best-effort shutdown.
            }
        }
    }
}
