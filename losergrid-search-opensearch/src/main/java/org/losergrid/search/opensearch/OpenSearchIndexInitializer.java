package org.losergrid.search.opensearch;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Idempotently creates per-application Losergrid OpenSearch indices with explicit mapping capacity
 * limits, system fields, and dynamic templates aligned with
 * {@link org.losergrid.core.index.IndexFieldType}.
 */
final class OpenSearchIndexInitializer {

    static final int DEFAULT_MAX_FIELDS_PER_APP = 1000;
    static final int MIN_MAX_FIELDS_PER_APP = 100;
    private static final int TEMPLATE_BASE_PRIORITY = 100;
    private static final String FIELD_LIMIT_SETTING = "index.mapping.total_fields.limit";

    private final OpenSearchHttpClient client;
    private final String indexPrefix;
    private final int maxFieldsPerApp;
    private final Set<UUID> ensuredApps = ConcurrentHashMap.newKeySet();

    OpenSearchIndexInitializer(OpenSearchHttpClient client, String indexPrefix, int maxFieldsPerApp) {
        this.client = Objects.requireNonNull(client, "client");
        this.indexPrefix = OpenSearchDocumentIds.normalizePrefix(indexPrefix);
        if (maxFieldsPerApp < MIN_MAX_FIELDS_PER_APP) {
            throw new IllegalArgumentException(
                    "maxFieldsPerApp must be >= " + MIN_MAX_FIELDS_PER_APP + ", got " + maxFieldsPerApp);
        }
        this.maxFieldsPerApp = maxFieldsPerApp;
    }

    static void verifyConnectivity(OpenSearchHttpClient client) {
        OpenSearchHttpClient.HttpResult resp = client.get("/_cluster/health");
        if (!resp.is2xx()) {
            throw new IllegalStateException("Failed connecting to OpenSearch cluster: HTTP "
                    + resp.statusCode() + " " + resp.body());
        }
    }

    /**
     * Registers an index template for {@code <indexPrefix>-*}, so that an index OpenSearch creates by
     * itself (a bulk write racing {@code deleteApp}) still gets the Losergrid mappings. A longer
     * prefix gets a higher priority: {@code losergrid-wide-*} wins over {@code losergrid-*}.
     */
    void ensureIndexTemplate() {
        ObjectNode template = client.mapper().createObjectNode();
        template.putArray("index_patterns").add(indexPrefix + "-*");
        template.put("priority", TEMPLATE_BASE_PRIORITY + indexPrefix.length());
        template.set("template", buildIndexDefinition(client.mapper(), maxFieldsPerApp));
        OpenSearchHttpClient.HttpResult resp = client.putJson(
                "/_index_template/" + URLEncoder.encode(indexPrefix, StandardCharsets.UTF_8), template);
        if (!resp.is2xx()) {
            throw new IllegalStateException("Failed creating OpenSearch index template '" + indexPrefix
                    + "': HTTP " + resp.statusCode() + " " + resp.body());
        }
    }

    String indexPrefix() {
        return indexPrefix;
    }

    String indexName(UUID appId) {
        return OpenSearchDocumentIds.indexName(indexPrefix, appId);
    }

    void ensureAppIndex(UUID appId) {
        Objects.requireNonNull(appId, "appId");
        if (ensuredApps.contains(appId)) {
            return;
        }
        ensureIndex(client, indexName(appId), maxFieldsPerApp);
        ensuredApps.add(appId);
    }

    void evictApp(UUID appId) {
        if (appId != null) {
            ensuredApps.remove(appId);
        }
    }

    static void ensureIndex(OpenSearchHttpClient client, String indexName, int maxFields) {
        String encoded = URLEncoder.encode(indexName, StandardCharsets.UTF_8);
        OpenSearchHttpClient.HttpResult head = client.head("/" + encoded);
        if (head.statusCode() == 200 && applyFieldLimit(client, encoded, indexName, maxFields)) {
            return;
        }
        if (head.statusCode() != 200 && head.statusCode() != 404) {
            throw new IllegalStateException("Failed checking OpenSearch index '" + indexName
                    + "': HTTP " + head.statusCode() + " " + head.body());
        }

        ObjectNode definition = buildIndexDefinition(client.mapper(), maxFields);
        OpenSearchHttpClient.HttpResult created = client.putJson("/" + encoded, definition);
        if (created.is2xx()) {
            return;
        }
        // Tolerate race if another node created the index simultaneously.
        if (created.statusCode() == 400 && created.body() != null
                && created.body().contains("resource_already_exists_exception")) {
            return;
        }
        throw new IllegalStateException("Failed creating OpenSearch index '" + indexName
                + "': HTTP " + created.statusCode() + " " + created.body());
    }

    /** Applies the configured field limit to an existing index; false if the index is gone. */
    private static boolean applyFieldLimit(
            OpenSearchHttpClient client, String encodedIndex, String indexName, int maxFields) {
        ObjectNode settings = client.mapper().createObjectNode();
        settings.put(FIELD_LIMIT_SETTING, maxFields);
        OpenSearchHttpClient.HttpResult resp = client.putJson("/" + encodedIndex + "/_settings", settings);
        if (resp.statusCode() == 404) {
            return false;
        }
        if (!resp.is2xx()) {
            throw new IllegalStateException("Failed updating field limit of OpenSearch index '" + indexName
                    + "': HTTP " + resp.statusCode() + " " + resp.body());
        }
        return true;
    }

    static ObjectNode buildIndexDefinition(ObjectMapper mapper, int maxFields) {
        ObjectNode root = mapper.createObjectNode();

        ObjectNode settings = root.putObject("settings");
        settings.put("number_of_shards", 1);
        settings.put("number_of_replicas", 0);
        settings.put(FIELD_LIMIT_SETTING, maxFields);

        ObjectNode mappings = root.putObject("mappings");
        ArrayNode templates = mappings.putArray("dynamic_templates");

        // Must stay in sync with org.losergrid.core.index.IndexFieldType.
        addTemplate(templates, mapper, "losergrid_txts", "p.*_txts", "text");
        addTemplate(templates, mapper, "losergrid_txt", "p.*_txt", "text");
        addTemplate(templates, mapper, "losergrid_ss", "p.*_ss", "keyword");
        addTemplate(templates, mapper, "losergrid_s", "p.*_s", "keyword");
        addTemplate(templates, mapper, "losergrid_ls", "p.*_ls", "long");
        addTemplate(templates, mapper, "losergrid_l", "p.*_l", "long");
        addTemplate(templates, mapper, "losergrid_ds", "p.*_ds", "double");
        addTemplate(templates, mapper, "losergrid_d", "p.*_d", "double");
        addTemplate(templates, mapper, "losergrid_bs", "p.*_bs", "boolean");
        addTemplate(templates, mapper, "losergrid_b", "p.*_b", "boolean");
        addTemplate(templates, mapper, "losergrid_dt", "p.*_dt", "date");
        addTemplate(templates, mapper, "losergrid_p", "p.*_p", "geo_point");

        ObjectNode properties = mappings.putObject("properties");
        properties.putObject("id").put("type", "keyword");
        properties.putObject("app_id_s").put("type", "keyword");
        properties.putObject("entity_id_s").put("type", "keyword");
        properties.putObject("col_s").put("type", "keyword");
        properties.putObject("type_s").put("type", "keyword");
        properties.putObject("version_l").put("type", "long");
        properties.putObject("edges_in_ss").put("type", "keyword");
        properties.putObject("edges_out_ss").put("type", "keyword");

        ObjectNode pProps = properties.putObject("p").putObject("properties");
        pProps.putObject("created_l").put("type", "long");
        pProps.putObject("created_dt").put("type", "date");
        pProps.putObject("modified_l").put("type", "long");
        pProps.putObject("modified_dt").put("type", "date");

        return root;
    }

    private static void addTemplate(
            ArrayNode templates, ObjectMapper mapper, String name, String pathMatch, String type) {
        ObjectNode wrapper = mapper.createObjectNode();
        ObjectNode body = wrapper.putObject(name);
        body.put("path_match", pathMatch);
        body.putObject("mapping").put("type", type);
        templates.add(wrapper);
    }
}
