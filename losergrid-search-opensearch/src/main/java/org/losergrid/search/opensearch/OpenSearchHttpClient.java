package org.losergrid.search.opensearch;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;
import java.util.Objects;

/**
 * Thin HTTP/JSON client for OpenSearch's REST API built on {@link HttpClient} and Jackson.
 */
final class OpenSearchHttpClient implements AutoCloseable {

    private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(10);
    private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(30);

    record HttpResult(int statusCode, String body) {
        boolean is2xx() {
            return statusCode >= 200 && statusCode < 300;
        }
    }

    private final String baseUrl;
    private final String basicAuthHeader;
    private final HttpClient http;
    private final ObjectMapper mapper;

    OpenSearchHttpClient(String baseUrl, String username, String password, ObjectMapper mapper) {
        Objects.requireNonNull(baseUrl, "baseUrl");
        this.baseUrl = baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl;
        this.mapper = Objects.requireNonNull(mapper, "mapper");
        if (username != null && !username.isBlank()) {
            String raw = username + ":" + (password == null ? "" : password);
            this.basicAuthHeader = "Basic " + Base64.getEncoder().encodeToString(raw.getBytes(StandardCharsets.UTF_8));
        } else {
            this.basicAuthHeader = null;
        }
        this.http = HttpClient.newBuilder()
                .connectTimeout(CONNECT_TIMEOUT)
                .build();
    }

    ObjectMapper mapper() {
        return mapper;
    }

    HttpResult head(String path) {
        return send(requestBuilder(path).method("HEAD", HttpRequest.BodyPublishers.noBody()).build());
    }

    HttpResult get(String path) {
        return send(requestBuilder(path).GET().build());
    }

    HttpResult putJson(String path, Object body) {
        return send(requestBuilder(path)
                .header("Content-Type", "application/json")
                .PUT(HttpRequest.BodyPublishers.ofString(toJson(body), StandardCharsets.UTF_8))
                .build());
    }

    HttpResult postJson(String path, Object body) {
        String json = body == null ? "" : toJson(body);
        HttpRequest.Builder builder = requestBuilder(path)
                .POST(HttpRequest.BodyPublishers.ofString(json, StandardCharsets.UTF_8));
        if (body != null) {
            builder.header("Content-Type", "application/json");
        }
        return send(builder.build());
    }

    HttpResult postNdjson(String path, String ndjson) {
        return send(requestBuilder(path)
                .header("Content-Type", "application/x-ndjson")
                .POST(HttpRequest.BodyPublishers.ofString(ndjson, StandardCharsets.UTF_8))
                .build());
    }

    HttpResult deleteJson(String path, Object body) {
        String json = body == null ? "" : toJson(body);
        HttpRequest.Builder builder = requestBuilder(path)
                .method("DELETE", HttpRequest.BodyPublishers.ofString(json, StandardCharsets.UTF_8));
        if (body != null) {
            builder.header("Content-Type", "application/json");
        }
        return send(builder.build());
    }

    JsonNode parseJson(String body) {
        try {
            return mapper.readTree(body);
        } catch (IOException e) {
            throw new UncheckedIOException("Failed to parse OpenSearch JSON response", e);
        }
    }

    String toJson(Object value) {
        try {
            return mapper.writeValueAsString(value);
        } catch (IOException e) {
            throw new UncheckedIOException("Failed to serialize OpenSearch JSON request", e);
        }
    }

    private HttpRequest.Builder requestBuilder(String path) {
        String fullUrl = path.startsWith("/") ? baseUrl + path : baseUrl + "/" + path;
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(fullUrl))
                .timeout(REQUEST_TIMEOUT);
        if (basicAuthHeader != null) {
            builder.header("Authorization", basicAuthHeader);
        }
        return builder;
    }

    private HttpResult send(HttpRequest request) {
        try {
            HttpResponse<String> resp = http.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            return new HttpResult(resp.statusCode(), resp.body());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while calling OpenSearch", e);
        } catch (IOException e) {
            throw new UncheckedIOException("OpenSearch request failed: " + request.method() + " " + request.uri(), e);
        }
    }

    @Override
    public void close() {
        http.close();
    }
}
