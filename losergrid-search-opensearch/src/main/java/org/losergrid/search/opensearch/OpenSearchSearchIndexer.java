package org.losergrid.search.opensearch;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import org.losergrid.search.IndexBatchResult;
import org.losergrid.search.IndexDocument;
import org.losergrid.search.IndexDocumentId;
import org.losergrid.search.SearchIndexer;

/**
 * OpenSearch implementation of {@link SearchIndexer} with per-application indices, {@code _mget}
 * version checks, and {@code if_seq_no}/{@code if_primary_term} optimistic concurrency control on
 * {@code _bulk}.
 */
public final class OpenSearchSearchIndexer implements SearchIndexer {

    private static final int MAX_CONFLICT_RETRIES = 3;

    private final OpenSearchHttpClient client;
    private final OpenSearchIndexInitializer indexInitializer;
    private final String encodedIndexWildcard;
    private final OpenSearchDocumentBuilder docBuilder;

    OpenSearchSearchIndexer(OpenSearchHttpClient client, OpenSearchIndexInitializer indexInitializer) {
        this.client = Objects.requireNonNull(client, "client");
        this.indexInitializer = Objects.requireNonNull(indexInitializer, "indexInitializer");
        this.encodedIndexWildcard = URLEncoder.encode(indexInitializer.indexPrefix() + "-*", StandardCharsets.UTF_8);
        this.docBuilder = new OpenSearchDocumentBuilder(client.mapper());
    }

    @Override
    public IndexBatchResult upsertBatch(List<IndexDocument> docs, boolean sync) {
        if (docs == null || docs.isEmpty()) {
            return new IndexBatchResult(0, 0, 0);
        }

        // Coalesce duplicate IDs within the batch, keeping the highest version (equal versions allowed).
        Map<String, IndexDocument> pending = new LinkedHashMap<>();
        for (IndexDocument doc : docs) {
            pending.merge(OpenSearchDocumentIds.of(doc.id()), doc,
                    (prev, next) -> next.version() >= prev.version() ? next : prev);
        }
        int totalUpserted = 0;

        for (int attempt = 0; !pending.isEmpty(); attempt++) {
            ensureAppIndices(pending.values());
            Map<String, ExistingVersion> existing = fetchExistingVersions(pending);
            List<Map.Entry<String, IndexDocument>> accepted = new ArrayList<>(pending.size());
            StringBuilder ndjson = new StringBuilder(pending.size() * 256);

            for (Map.Entry<String, IndexDocument> entry : pending.entrySet()) {
                String id = entry.getKey();
                IndexDocument doc = entry.getValue();
                ExistingVersion current = existing.get(id);
                if (current != null && current.entityVersion() > doc.version()) {
                    continue;
                }

                String appIndex = indexInitializer.indexName(doc.appId());
                ObjectNode meta = client.mapper().createObjectNode();
                if (current == null) {
                    ObjectNode action = meta.putObject("create");
                    action.put("_index", appIndex);
                    action.put("_id", id);
                    action.put("routing", doc.appId().toString());
                } else {
                    ObjectNode action = meta.putObject("index");
                    action.put("_index", appIndex);
                    action.put("_id", id);
                    action.put("routing", doc.appId().toString());
                    action.put("if_seq_no", current.seqNo());
                    action.put("if_primary_term", current.primaryTerm());
                }

                accepted.add(entry);
                ndjson.append(client.toJson(meta)).append('\n');
                ndjson.append(client.toJson(docBuilder.build(doc))).append('\n');
            }

            if (accepted.isEmpty()) {
                break;
            }

            String path = sync ? "/_bulk?refresh=wait_for" : "/_bulk";
            OpenSearchHttpClient.HttpResult resp = client.postNdjson(path, ndjson.toString());
            if (!resp.is2xx()) {
                throw new IllegalStateException("OpenSearch bulk upsert failed: HTTP "
                        + resp.statusCode() + " " + resp.body());
            }

            JsonNode body = client.parseJson(resp.body());
            JsonNode items = body.path("items");
            if (items.size() != accepted.size()) {
                throw new IllegalStateException("OpenSearch bulk upsert returned " + items.size()
                        + " items for " + accepted.size() + " requests");
            }

            Map<String, IndexDocument> conflicts = new LinkedHashMap<>();
            for (int i = 0; i < accepted.size(); i++) {
                JsonNode item = items.get(i);
                JsonNode result = item.has("create") ? item.path("create") : item.path("index");
                int status = result.path("status").asInt();
                if (status >= 200 && status < 300) {
                    totalUpserted++;
                } else if (status == 409) {
                    Map.Entry<String, IndexDocument> conflicted = accepted.get(i);
                    conflicts.put(conflicted.getKey(), conflicted.getValue());
                } else {
                    throw new IllegalStateException("OpenSearch bulk upsert item failed (HTTP "
                            + status + "): " + result);
                }
            }

            if (conflicts.isEmpty()) {
                break;
            }
            if (attempt >= MAX_CONFLICT_RETRIES) {
                throw new IllegalStateException("OpenSearch bulk upsert conflicted after "
                        + (MAX_CONFLICT_RETRIES + 1) + " attempts for " + conflicts.size() + " document(s)");
            }
            pending = conflicts;
        }

        return new IndexBatchResult(totalUpserted, 0, docs.size() - totalUpserted);
    }

    private void ensureAppIndices(Iterable<IndexDocument> docs) {
        for (IndexDocument doc : docs) {
            indexInitializer.ensureAppIndex(doc.appId());
        }
    }

    private record ExistingVersion(long entityVersion, long seqNo, long primaryTerm) {
    }

    private Map<String, ExistingVersion> fetchExistingVersions(Map<String, IndexDocument> batch) {
        ObjectNode request = client.mapper().createObjectNode();
        ArrayNode docsArray = request.putArray("docs");
        for (Map.Entry<String, IndexDocument> entry : batch.entrySet()) {
            IndexDocument doc = entry.getValue();
            ObjectNode spec = docsArray.addObject();
            spec.put("_index", indexInitializer.indexName(doc.appId()));
            spec.put("_id", entry.getKey());
            spec.put("routing", doc.appId().toString());
        }

        OpenSearchHttpClient.HttpResult resp = client.postJson(
                "/_mget?_source_includes=version_l", request);
        if (!resp.is2xx()) {
            throw new IllegalStateException("OpenSearch _mget version lookup failed: HTTP "
                    + resp.statusCode() + " " + resp.body());
        }

        Map<String, ExistingVersion> versions = new HashMap<>(batch.size());
        JsonNode root = client.parseJson(resp.body());
        for (JsonNode doc : root.path("docs")) {
            if (doc.path("found").asBoolean(false)) {
                String id = doc.path("_id").asText();
                long entityVersion = doc.path("_source").path("version_l").asLong(0L);
                long seqNo = doc.path("_seq_no").asLong();
                long primaryTerm = doc.path("_primary_term").asLong();
                versions.put(id, new ExistingVersion(entityVersion, seqNo, primaryTerm));
            } else if (doc.has("error")) {
                String errorType = doc.path("error").path("type").asText("");
                if ("index_not_found_exception".equals(errorType)) {
                    IndexDocument missing = batch.get(doc.path("_id").asText());
                    if (missing != null) {
                        indexInitializer.evictApp(missing.appId());
                        indexInitializer.ensureAppIndex(missing.appId());
                    }
                } else {
                    throw new IllegalStateException("OpenSearch _mget item failed: " + doc);
                }
            }
        }
        return versions;
    }

    @Override
    public int upsertReindexBatch(List<IndexDocument> docs) {
        if (docs == null || docs.isEmpty()) {
            return 0;
        }
        ensureAppIndices(docs);

        StringBuilder ndjson = new StringBuilder(docs.size() * 256);
        for (IndexDocument doc : docs) {
            ObjectNode meta = client.mapper().createObjectNode();
            ObjectNode action = meta.putObject("index");
            action.put("_index", indexInitializer.indexName(doc.appId()));
            action.put("_id", OpenSearchDocumentIds.of(doc.id()));
            action.put("routing", doc.appId().toString());

            ndjson.append(client.toJson(meta)).append('\n');
            ndjson.append(client.toJson(docBuilder.build(doc))).append('\n');
        }

        OpenSearchHttpClient.HttpResult resp = client.postNdjson("/_bulk", ndjson.toString());
        if (!resp.is2xx()) {
            throw new IllegalStateException("OpenSearch bulk reindex failed: HTTP "
                    + resp.statusCode() + " " + resp.body());
        }

        JsonNode body = client.parseJson(resp.body());
        if (body.path("errors").asBoolean(false)) {
            throw new IllegalStateException("OpenSearch bulk reindex reported item errors: " + resp.body());
        }
        return docs.size();
    }

    @Override
    public int deleteBatch(List<IndexDocumentId> ids, boolean sync) {
        if (ids == null || ids.isEmpty()) {
            return 0;
        }

        StringBuilder ndjson = new StringBuilder(ids.size() * 96);
        for (IndexDocumentId id : ids) {
            ObjectNode meta = client.mapper().createObjectNode();
            ObjectNode action = meta.putObject("delete");
            action.put("_index", indexInitializer.indexName(id.appId()));
            action.put("_id", OpenSearchDocumentIds.of(id));
            action.put("routing", id.appId().toString());
            ndjson.append(client.toJson(meta)).append('\n');
        }

        String path = sync ? "/_bulk?refresh=wait_for" : "/_bulk";
        OpenSearchHttpClient.HttpResult resp = client.postNdjson(path, ndjson.toString());
        if (!resp.is2xx()) {
            throw new IllegalStateException("OpenSearch bulk delete failed: HTTP "
                    + resp.statusCode() + " " + resp.body());
        }

        JsonNode body = client.parseJson(resp.body());
        for (JsonNode item : body.path("items")) {
            JsonNode result = item.path("delete");
            int status = result.path("status").asInt();
            if ((status < 200 || status >= 300) && status != 404) {
                throw new IllegalStateException("OpenSearch bulk delete item failed (HTTP "
                        + status + "): " + result);
            }
        }
        return ids.size();
    }

    @Override
    public void deleteApp(UUID appId) {
        Objects.requireNonNull(appId, "appId");
        indexInitializer.evictApp(appId);
        String encodedAppIndex = URLEncoder.encode(indexInitializer.indexName(appId), StandardCharsets.UTF_8);
        OpenSearchHttpClient.HttpResult resp = client.deleteJson("/" + encodedAppIndex, null);
        indexInitializer.evictApp(appId);
        if (!resp.is2xx() && resp.statusCode() != 404) {
            throw new IllegalStateException("OpenSearch deleteApp failed for app " + appId
                    + ": HTTP " + resp.statusCode() + " " + resp.body());
        }
    }

    @Override
    public void commit() {
        OpenSearchHttpClient.HttpResult resp = client.postJson(
                "/" + encodedIndexWildcard + "/_refresh?ignore_unavailable=true&allow_no_indices=true", null);
        if (!resp.is2xx() && resp.statusCode() != 404) {
            throw new IllegalStateException("OpenSearch refresh failed: HTTP "
                    + resp.statusCode() + " " + resp.body());
        }
    }
}
