package org.losergrid.core.index;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.time.Instant;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

class JsonFlattenerTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    @Test
    void flattensScalarsNestedObjectsDatesGeoAndArrays() {
        ObjectNode root = MAPPER.createObjectNode();
        root.put("uuid", "ignored-reserved");
        root.put("name", "Thai Villa");
        root.put("seats", 42);
        root.put("rating", 4.8);
        root.put("open", true);
        root.put("openedAt", "2026-01-15T12:30:00Z");
        root.putNull("emptyField");

        root.putObject("address").put("city", "Raleigh").put("zip", 27601);
        root.putObject("location").put("latitude", 35.7796).put("longitude", -78.6382);

        ArrayNode tags = root.putArray("tags");
        tags.add("Thai").add("Curry");
        root.putArray("scores").add(10).add(20);
        root.putArray("weights").add(1.5).add(2.5);
        root.putArray("flags").add(true).add(false);

        ArrayNode items = root.putArray("items");
        items.addObject().put("sku", "A1").put("qty", 2);
        items.addObject().put("sku", "B2").put("qty", 5);

        Map<String, Object> flat = new JsonFlattener().flatten(root);

        assertThat(flat).doesNotContainKeys("p.uuid_s", "p.emptyField_s");
        assertThat(flat.get("p.name_s")).isEqualTo("thai villa");
        assertThat(flat.get("p.name_txt")).isEqualTo("Thai Villa");
        assertThat(flat.get("p.seats_l")).isEqualTo(42L);
        assertThat(flat.get("p.rating_d")).isEqualTo(4.8d);
        assertThat(flat.get("p.open_b")).isEqualTo(true);
        assertThat(flat.get("p.openedAt_dt")).isEqualTo(Date.from(Instant.parse("2026-01-15T12:30:00Z")));

        assertThat(flat.get("p.address.city_s")).isEqualTo("raleigh");
        assertThat(flat.get("p.address.city_txt")).isEqualTo("Raleigh");
        assertThat(flat.get("p.address.zip_l")).isEqualTo(27601L);

        assertThat(flat.get("p.location_p")).isEqualTo("35.7796,-78.6382");
        assertThat(flat.get("p.location.latitude_d")).isEqualTo(35.7796d);
        assertThat(flat.get("p.location.longitude_d")).isEqualTo(-78.6382d);

        assertThat(flat.get("p.tags_ss")).isEqualTo(List.of("thai", "curry"));
        assertThat(flat.get("p.tags_txts")).isEqualTo(List.of("Thai", "Curry"));
        assertThat(flat.get("p.scores_ls")).isEqualTo(List.of(10L, 20L));
        assertThat(flat.get("p.weights_ds")).isEqualTo(List.of(1.5d, 2.5d));
        assertThat(flat.get("p.flags_bs")).isEqualTo(List.of(true, false));

        assertThat(flat.get("p.items.sku_ss")).isEqualTo(List.of("a1", "b2"));
        assertThat(flat.get("p.items.sku_txts")).isEqualTo(List.of("A1", "B2"));
        assertThat(flat.get("p.items.qty_ls")).isEqualTo(List.of(2L, 5L));
    }

    @Test
    void separatesDynamicTypeCollisionsBySuffix() {
        JsonFlattener flattener = new JsonFlattener();
        Map<String, Object> doc1 = flattener.flatten(MAPPER.createObjectNode().put("age", "42"));
        Map<String, Object> doc2 = flattener.flatten(MAPPER.createObjectNode().put("age", 42));

        assertThat(doc1).containsEntry("p.age_s", "42").doesNotContainKey("p.age_l");
        assertThat(doc2).containsEntry("p.age_l", 42L).doesNotContainKey("p.age_s");
    }

    @Test
    void enforcesMaxDepthMaxFieldsAndExclusions() {
        ObjectNode root = MAPPER.createObjectNode();
        root.put("keep", "yes");
        root.put("secretBlob", "huge");
        root.putObject("a").putObject("b").put("c", "too-deep");

        JsonFlattener depthAndExclude = new JsonFlattener(10, 2, Set.of("secretBlob"));
        Map<String, Object> out = depthAndExclude.flatten(root);
        assertThat(out).containsKey("p.keep_s");
        assertThat(out).doesNotContainKeys("p.secretBlob_s", "p.a.b.c_s");

        ObjectNode many = MAPPER.createObjectNode();
        for (int i = 0; i < 10; i++) {
            many.put("f" + i, i);
        }
        Map<String, Object> capped = new JsonFlattener(3, 8, Set.of()).flatten(many);
        assertThat(capped).hasSize(3);
    }
}
