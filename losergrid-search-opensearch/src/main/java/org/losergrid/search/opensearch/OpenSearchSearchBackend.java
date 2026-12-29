package org.losergrid.search.opensearch;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Duration;
import java.util.Map;
import java.util.Objects;
import org.losergrid.search.SearchBackend;
import org.losergrid.search.SearchHealth;
import org.losergrid.search.SearchIndexer;
import org.losergrid.search.SearchQueryEngine;

/**
 * OpenSearch implementation of {@link SearchBackend} using the JDK HTTP client and Jackson, with
 * per-application indices ({@code <indexPrefix>-<appId>}) for mapping isolation.
 */
public final class OpenSearchSearchBackend implements SearchBackend {

    public static final String BACKEND_NAME = "opensearch";
    public static final Duration DEFAULT_PIT_KEEP_ALIVE = Duration.ofMinutes(5);
    public static final int DEFAULT_MAX_FIELDS_PER_APP = OpenSearchIndexInitializer.DEFAULT_MAX_FIELDS_PER_APP;

    private final OpenSearchHttpClient client;
    private final String indexPrefix;
    private final OpenSearchSearchIndexer indexer;
    private final OpenSearchSearchQueryEngine queryEngine;

    private OpenSearchSearchBackend(
            OpenSearchHttpClient client,
            OpenSearchIndexInitializer indexInitializer,
            Duration pitKeepAlive) {
        this.client = client;
        this.indexPrefix = indexInitializer.indexPrefix();
        this.indexer = new OpenSearchSearchIndexer(client, indexInitializer);
        this.queryEngine = new OpenSearchSearchQueryEngine(client, indexPrefix, pitKeepAlive);
    }

    public static OpenSearchSearchBackend connect(String url, String indexPrefix) {
        return connect(url, indexPrefix, null, null, DEFAULT_PIT_KEEP_ALIVE,
                DEFAULT_MAX_FIELDS_PER_APP, new ObjectMapper());
    }

    public static OpenSearchSearchBackend connect(
            String url,
            String indexPrefix,
            String username,
            String password,
            Duration pitKeepAlive,
            ObjectMapper mapper) {
        return connect(url, indexPrefix, username, password, pitKeepAlive, DEFAULT_MAX_FIELDS_PER_APP, mapper);
    }

    public static OpenSearchSearchBackend connect(
            String url,
            String indexPrefix,
            String username,
            String password,
            Duration pitKeepAlive,
            int maxFieldsPerApp,
            ObjectMapper mapper) {
        Objects.requireNonNull(url, "url");
        String normalizedPrefix = OpenSearchDocumentIds.normalizePrefix(indexPrefix);
        Duration keepAlive = pitKeepAlive == null ? DEFAULT_PIT_KEEP_ALIVE : pitKeepAlive;
        ObjectMapper objectMapper = mapper == null ? new ObjectMapper() : mapper;

        OpenSearchHttpClient httpClient = new OpenSearchHttpClient(url, username, password, objectMapper);
        try {
            OpenSearchIndexInitializer initializer =
                    new OpenSearchIndexInitializer(httpClient, normalizedPrefix, maxFieldsPerApp);
            OpenSearchIndexInitializer.verifyConnectivity(httpClient);
            initializer.ensureIndexTemplate();
            return new OpenSearchSearchBackend(httpClient, initializer, keepAlive);
        } catch (RuntimeException e) {
            httpClient.close();
            throw e;
        }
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
            OpenSearchHttpClient.HttpResult resp = client.get("/_cluster/health");
            if (!resp.is2xx()) {
                return SearchHealth.down(BACKEND_NAME, Map.of(
                        "index_prefix", indexPrefix,
                        "status", "http_" + resp.statusCode()));
            }
            JsonNode json = client.parseJson(resp.body());
            String status = json.path("status").asText("unknown");
            boolean up = "green".equalsIgnoreCase(status) || "yellow".equalsIgnoreCase(status);
            Map<String, String> details = Map.of("index_prefix", indexPrefix, "cluster_status", status);
            return up ? SearchHealth.up(BACKEND_NAME, details) : SearchHealth.down(BACKEND_NAME, details);
        } catch (Exception e) {
            return SearchHealth.down(BACKEND_NAME, Map.of(
                    "index_prefix", indexPrefix,
                    "error", e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName()));
        }
    }

    @Override
    public void close() {
        client.close();
    }
}
