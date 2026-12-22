package org.losergrid.search.opensearch;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;
import java.util.Objects;
import org.losergrid.search.SearchBackend;
import org.losergrid.search.SearchHealth;
import org.losergrid.search.SearchIndexer;
import org.losergrid.search.SearchQueryEngine;

/**
 * OpenSearch implementation of {@link SearchBackend} using the JDK HTTP client and Jackson.
 */
public final class OpenSearchSearchBackend implements SearchBackend {

    public static final String BACKEND_NAME = "opensearch";
    public static final Duration DEFAULT_PIT_KEEP_ALIVE = Duration.ofMinutes(5);

    private final OpenSearchHttpClient client;
    private final String indexName;
    private final String encodedIndex;
    private final OpenSearchSearchIndexer indexer;
    private final OpenSearchSearchQueryEngine queryEngine;

    private OpenSearchSearchBackend(
            OpenSearchHttpClient client, String indexName, Duration pitKeepAlive) {
        this.client = client;
        this.indexName = indexName;
        this.encodedIndex = URLEncoder.encode(indexName, StandardCharsets.UTF_8);
        this.indexer = new OpenSearchSearchIndexer(client, indexName);
        this.queryEngine = new OpenSearchSearchQueryEngine(client, indexName, pitKeepAlive);
    }

    public static OpenSearchSearchBackend connect(String url, String indexName) {
        return connect(url, indexName, null, null, DEFAULT_PIT_KEEP_ALIVE, new ObjectMapper());
    }

    public static OpenSearchSearchBackend connect(
            String url,
            String indexName,
            String username,
            String password,
            Duration pitKeepAlive,
            ObjectMapper mapper) {
        Objects.requireNonNull(url, "url");
        Objects.requireNonNull(indexName, "indexName");
        Duration keepAlive = pitKeepAlive == null ? DEFAULT_PIT_KEEP_ALIVE : pitKeepAlive;
        ObjectMapper objectMapper = mapper == null ? new ObjectMapper() : mapper;

        OpenSearchHttpClient httpClient = new OpenSearchHttpClient(url, username, password, objectMapper);
        try {
            OpenSearchIndexInitializer.ensureIndex(httpClient, indexName);
            return new OpenSearchSearchBackend(httpClient, indexName, keepAlive);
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
            OpenSearchHttpClient.HttpResult resp = client.get("/_cluster/health/" + encodedIndex);
            if (!resp.is2xx()) {
                return SearchHealth.down(BACKEND_NAME, Map.of(
                        "index", indexName,
                        "status", "http_" + resp.statusCode()));
            }
            JsonNode json = client.parseJson(resp.body());
            String status = json.path("status").asText("unknown");
            boolean up = "green".equalsIgnoreCase(status) || "yellow".equalsIgnoreCase(status);
            Map<String, String> details = Map.of("index", indexName, "cluster_status", status);
            return up ? SearchHealth.up(BACKEND_NAME, details) : SearchHealth.down(BACKEND_NAME, details);
        } catch (Exception e) {
            return SearchHealth.down(BACKEND_NAME, Map.of(
                    "index", indexName,
                    "error", e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName()));
        }
    }

    @Override
    public void close() {
        client.close();
    }
}
