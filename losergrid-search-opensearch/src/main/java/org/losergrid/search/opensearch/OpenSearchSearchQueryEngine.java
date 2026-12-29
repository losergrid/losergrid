package org.losergrid.search.opensearch;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;
import org.losergrid.core.exception.BadRequestException;
import org.losergrid.ql.QueryScope;
import org.losergrid.ql.ast.QlQuery;
import org.losergrid.search.EntityRef;
import org.losergrid.search.SearchPage;
import org.losergrid.search.SearchQueryEngine;

/**
 * OpenSearch implementation of {@link SearchQueryEngine} using Point-in-Time (PIT) snapshots and
 * {@code search_after} with {@code limit + 1} lookahead so each page takes a single search call.
 */
public final class OpenSearchSearchQueryEngine implements SearchQueryEngine {

    private final OpenSearchHttpClient client;
    private final String indexPrefix;
    private final String pitKeepAlive;
    private final OpenSearchQueryCompiler compiler;

    OpenSearchSearchQueryEngine(OpenSearchHttpClient client, String indexPrefix, Duration pitKeepAlive) {
        this.client = Objects.requireNonNull(client, "client");
        this.indexPrefix = OpenSearchDocumentIds.normalizePrefix(indexPrefix);
        Objects.requireNonNull(pitKeepAlive, "pitKeepAlive");
        this.pitKeepAlive = Math.max(1L, pitKeepAlive.toSeconds()) + "s";
        this.compiler = new OpenSearchQueryCompiler(client.mapper());
    }

    @Override
    public SearchPage execute(QlQuery ast, QueryScope scope, int limit, String cursor) {
        Objects.requireNonNull(ast, "ast");
        Objects.requireNonNull(scope, "scope");
        if (limit < 1 || limit > OpenSearchQueryCompiler.MAX_LIMIT) {
            throw new BadRequestException("invalid_limit",
                    "limit must be between 1 and " + OpenSearchQueryCompiler.MAX_LIMIT);
        }

        String pitId;
        ObjectNode requestBody;
        boolean openedNewPit = cursor == null || cursor.isBlank();
        if (openedNewPit) {
            // Compile first: an invalid query must fail even if the app has no index yet.
            requestBody = compiler.compile(ast, scope, limit + 1, null, null, null);
            pitId = openPit(OpenSearchDocumentIds.indexName(indexPrefix, scope.appId()));
            if (pitId == null) {
                return SearchPage.verified(List.of(), null);
            }
            OpenSearchQueryCompiler.attachPit(requestBody, pitId, pitKeepAlive);
        } else {
            DecodedCursor decoded = decodeCursor(cursor);
            pitId = decoded.pitId();
            requestBody = compiler.compile(ast, scope, limit + 1, pitId, pitKeepAlive, decoded.sortValues());
        }

        OpenSearchHttpClient.HttpResult resp;
        try {
            resp = client.postJson("/_search", requestBody);
        } catch (RuntimeException e) {
            if (openedNewPit) {
                closePitQuietly(pitId);
            }
            throw e;
        }
        if (!resp.is2xx()) {
            if (openedNewPit) {
                closePitQuietly(pitId);
            }
            if (isCursorError(resp, !openedNewPit)) {
                throw new BadRequestException("invalid_cursor", "Search cursor expired or invalid");
            }
            if (resp.statusCode() == 400) {
                throw new BadRequestException("invalid_query", "Invalid ql query: " + resp.body());
            }
            throw new IllegalStateException("OpenSearch query failed: HTTP "
                    + resp.statusCode() + " " + resp.body());
        }

        JsonNode root = client.parseJson(resp.body());
        String refreshedPitId = root.path("pit_id").asText(pitId);
        JsonNode rawHits = root.path("hits").path("hits");

        int totalReturned = rawHits.size();
        boolean hasMore = totalReturned > limit;
        int pageCount = Math.min(totalReturned, limit);

        List<EntityRef> refs = new ArrayList<>(pageCount);
        JsonNode lastIncludedHit = null;
        for (int i = 0; i < pageCount; i++) {
            JsonNode hit = rawHits.get(i);
            lastIncludedHit = hit;
            JsonNode src = hit.path("_source");
            String idStr = src.path("entity_id_s").asText(null);
            String col = src.path("col_s").asText(null);
            if (idStr != null && col != null) {
                refs.add(new EntityRef(col, UUID.fromString(idStr)));
            }
        }

        if (hasMore && lastIncludedHit != null && lastIncludedHit.path("sort").isArray()) {
            String nextCursor = encodeCursor(refreshedPitId, (ArrayNode) lastIncludedHit.path("sort"));
            return SearchPage.verified(refs, nextCursor);
        }

        closePitQuietly(refreshedPitId);
        return SearchPage.verified(refs, null);
    }

    private String openPit(String appIndex) {
        String encodedAppIndex = URLEncoder.encode(appIndex, StandardCharsets.UTF_8);
        OpenSearchHttpClient.HttpResult resp = client.postJson(
                "/" + encodedAppIndex + "/_search/point_in_time?keep_alive=" + pitKeepAlive, null);
        if (resp.statusCode() == 404 && resp.body() != null
                && resp.body().contains("index_not_found_exception")) {
            return null;
        }
        if (!resp.is2xx()) {
            throw new IllegalStateException("Failed to open OpenSearch PIT: HTTP "
                    + resp.statusCode() + " " + resp.body());
        }
        String pitId = client.parseJson(resp.body()).path("pit_id").asText(null);
        if (pitId == null || pitId.isBlank()) {
            throw new IllegalStateException("OpenSearch PIT response missing pit_id: " + resp.body());
        }
        return pitId;
    }

    private void closePitQuietly(String pitId) {
        if (pitId == null || pitId.isBlank()) {
            return;
        }
        try {
            ObjectNode body = client.mapper().createObjectNode();
            body.putArray("pit_id").add(pitId);
            client.deleteJson("/_search/point_in_time", body);
        } catch (RuntimeException ignored) {
            // PIT expires automatically after pitKeepAlive.
        }
    }

    private static boolean isCursorError(OpenSearchHttpClient.HttpResult resp, boolean hadCursor) {
        if (!hadCursor || (resp.statusCode() != 400 && resp.statusCode() != 404)) {
            return false;
        }
        String body = resp.body();
        if (body == null) {
            return false;
        }
        String lower = body.toLowerCase(Locale.ROOT);
        return lower.contains("search_context_missing_exception")
                || lower.contains("no search context found")
                || lower.contains("pit_id")
                || lower.contains("pit id")
                || lower.contains("point in time")
                || lower.contains("point_in_time")
                || lower.contains("search_after")
                || lower.contains("invalid pit")
                || lower.contains("invalid id:");
    }

    private record DecodedCursor(String pitId, ArrayNode sortValues) {
    }

    private String encodeCursor(String pitId, ArrayNode sortValues) {
        ObjectNode node = client.mapper().createObjectNode();
        node.put("p", pitId);
        node.set("s", sortValues);
        byte[] json = client.toJson(node).getBytes(StandardCharsets.UTF_8);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(json);
    }

    private DecodedCursor decodeCursor(String cursor) {
        try {
            byte[] decoded = Base64.getUrlDecoder().decode(cursor);
            JsonNode node = client.mapper().readTree(decoded);
            String pitId = node.path("p").asText(null);
            JsonNode sortNode = node.path("s");
            if (pitId == null || pitId.isBlank() || !sortNode.isArray() || sortNode.isEmpty()) {
                throw new BadRequestException("invalid_cursor", "Malformed search cursor");
            }
            return new DecodedCursor(pitId, (ArrayNode) sortNode);
        } catch (IllegalArgumentException | IOException e) {
            throw new BadRequestException("invalid_cursor", "Malformed search cursor", e);
        }
    }
}
