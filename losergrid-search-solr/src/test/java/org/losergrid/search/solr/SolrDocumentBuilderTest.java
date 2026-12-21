package org.losergrid.search.solr;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.time.Instant;
import java.util.Date;
import java.util.List;
import java.util.UUID;
import org.apache.solr.common.SolrInputDocument;
import org.junit.jupiter.api.Test;
import org.losergrid.core.index.JsonFlattener;
import org.losergrid.core.model.Entity;
import org.losergrid.search.IndexDocument;

class SolrDocumentBuilderTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    @Test
    void buildsCompositeIdSystemFieldsFlattenedPropertiesAndEdgeTokens() {
        UUID appId = UUID.fromString("7f9c2a10-4b21-11f1-8a11-0242ac120002");
        UUID entityId = UUID.fromString("a81b3e00-4b22-11f1-8a11-0242ac120002");
        Instant created = Instant.ofEpochMilli(1_700_000_000_000L);
        Instant modified = Instant.ofEpochMilli(1_700_000_005_000L);

        ObjectNode props = MAPPER.createObjectNode();
        props.put("name", "Thai Villa");
        props.put("rating", 4.8);
        props.putArray("tags").add("thai").add("curry");

        Entity entity = new Entity(entityId, "restaurants", "restaurant", "thai villa", 3L, created, modified, props);
        IndexDocument indexDoc = IndexDocument.fromEntity(
                appId,
                entity,
                new JsonFlattener().flatten(entity.properties()),
                List.of("likes:u1", "likes:u2"),
                List.of("featured_in:c1"));

        SolrInputDocument doc = new SolrDocumentBuilder().build(indexDoc);

        assertThat(doc.getFieldValue("id")).isEqualTo(appId + "!" + entityId);
        assertThat(doc.getFieldValue("app_id_s")).isEqualTo(appId.toString());
        assertThat(doc.getFieldValue("entity_id_s")).isEqualTo(entityId.toString());
        assertThat(doc.getFieldValue("col_s")).isEqualTo("restaurants");
        assertThat(doc.getFieldValue("type_s")).isEqualTo("restaurant");
        assertThat(doc.getFieldValue("version_l")).isEqualTo(3L);
        assertThat(doc.getFieldValue("p.created_l")).isEqualTo(1_700_000_000_000L);
        assertThat(doc.getFieldValue("p.created_dt")).isEqualTo(Date.from(created));
        assertThat(doc.getFieldValue("p.modified_l")).isEqualTo(1_700_000_005_000L);
        assertThat(doc.getFieldValue("p.modified_dt")).isEqualTo(Date.from(modified));
        assertThat(doc.getFieldValue("p.name_s")).isEqualTo("thai villa");
        assertThat(doc.getFieldValue("p.name_txt")).isEqualTo("Thai Villa");
        assertThat(doc.getFieldValue("p.rating_d")).isEqualTo(4.8d);
        assertThat(doc.getFieldValues("p.tags_ss")).containsExactly("thai", "curry");
        assertThat(doc.getFieldValues("edges_in_ss")).containsExactly("likes:u1", "likes:u2");
        assertThat(doc.getFieldValues("edges_out_ss")).containsExactly("featured_in:c1");
    }
}
