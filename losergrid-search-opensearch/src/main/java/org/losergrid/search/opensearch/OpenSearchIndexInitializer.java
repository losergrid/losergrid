package org.losergrid.search.opensearch;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;

/**
 * Idempotently creates the Losergrid OpenSearch index with explicit system fields and dynamic
 * templates aligned with {@link org.losergrid.core.index.IndexFieldType}.
 */
final class OpenSearchIndexInitializer {

    private OpenSearchIndexInitializer() {
    }

    static void ensureIndex(OpenSearchHttpClient client, String indexName) {
        String encoded = URLEncoder.encode(indexName, StandardCharsets.UTF_8);
        OpenSearchHttpClient.HttpResult head = client.head("/" + encoded);
        if (head.statusCode() == 200) {
            return;
        }
        if (head.statusCode() != 404) {
            throw new IllegalStateException("Failed checking OpenSearch index '" + indexName
                    + "': HTTP " + head.statusCode() + " " + head.body());
        }

        ObjectNode definition = buildIndexDefinition(client.mapper());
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

    static ObjectNode buildIndexDefinition(ObjectMapper mapper) {
        ObjectNode root = mapper.createObjectNode();

        ObjectNode settings = root.putObject("settings");
        settings.put("number_of_shards", 1);
        settings.put("number_of_replicas", 0);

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
