package org.losergrid.search.opensearch;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.losergrid.core.index.JsonFlattener;
import org.losergrid.core.model.Entity;
import org.losergrid.search.IndexDocument;

class OpenSearchDocumentBuilderTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    @Test
    void buildsSystemFieldsIsoDatesFlattenedPropertiesAndEdges() {
        UUID appId = UUID.fromString("7f9c2a10-4b21-11f1-8a11-0242ac120002");
        UUID entityId = UUID.fromString("a81b3e00-4b22-11f1-8a11-0242ac120002");
        Instant created = Instant.parse("2026-06-01T10:00:00Z");
        Instant modified = Instant.parse("2026-06-01T10:05:00Z");

        ObjectNode props = MAPPER.createObjectNode();
        props.put("name", "Thai Villa");
        props.put("rating", 4.8);
        props.put("openedAt", "2026-01-15T12:00:00Z");
        props.putArray("tags").add("thai").add("curry");
        props.putObject("location").put("latitude", 35.7796).put("longitude", -78.6382);

        Entity entity = new Entity(entityId, "restaurants", "restaurant", "thai villa", 3L, created, modified, props);
        IndexDocument indexDoc = IndexDocument.fromEntity(
                appId,
                entity,
                new JsonFlattener().flatten(entity.properties()),
                List.of("likes:u1"),
                List.of("featured_in:c1"));

        ObjectNode doc = new OpenSearchDocumentBuilder(MAPPER).build(indexDoc);

        assertThat(doc.get("id").asText()).isEqualTo(appId + "!" + entityId);
        assertThat(doc.get("app_id_s").asText()).isEqualTo(appId.toString());
        assertThat(doc.get("entity_id_s").asText()).isEqualTo(entityId.toString());
        assertThat(doc.get("col_s").asText()).isEqualTo("restaurants");
        assertThat(doc.get("type_s").asText()).isEqualTo("restaurant");
        assertThat(doc.get("version_l").asLong()).isEqualTo(3L);
        assertThat(doc.get("p.created_l").asLong()).isEqualTo(created.toEpochMilli());
        assertThat(doc.get("p.created_dt").asText()).isEqualTo("2026-06-01T10:00:00Z");
        assertThat(doc.get("p.openedAt_dt").asText()).isEqualTo("2026-01-15T12:00:00Z");
        assertThat(doc.get("p.name_s").asText()).isEqualTo("thai villa");
        assertThat(doc.get("p.name_txt").asText()).isEqualTo("Thai Villa");
        assertThat(doc.get("p.rating_d").asDouble()).isEqualTo(4.8d);
        assertThat(doc.get("p.location_p").asText()).isEqualTo("35.7796,-78.6382");
        assertThat(doc.get("p.tags_ss")).hasSize(2);
        assertThat(doc.get("edges_in_ss").get(0).asText()).isEqualTo("likes:u1");
        assertThat(doc.get("edges_out_ss").get(0).asText()).isEqualTo("featured_in:c1");
    }
}
