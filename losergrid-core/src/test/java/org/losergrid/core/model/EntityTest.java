package org.losergrid.core.model;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class EntityTest {

    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    void sanitizeStripsReservedFields() {
        ObjectNode input = mapper.createObjectNode();
        input.put("uuid", "fake");
        input.put("type", "wrong");
        input.put("created", 1L);
        input.put("modified", 2L);
        input.set("metadata", mapper.createObjectNode());
        input.put("name", "Thai Villa");
        input.put("rating", 4.8);

        ObjectNode clean = Entity.sanitize(input);
        assertThat(clean.has("uuid")).isFalse();
        assertThat(clean.has("type")).isFalse();
        assertThat(clean.has("created")).isFalse();
        assertThat(clean.has("modified")).isFalse();
        assertThat(clean.has("metadata")).isFalse();
        assertThat(clean.get("name").asText()).isEqualTo("Thai Villa");
        assertThat(clean.get("rating").asDouble()).isEqualTo(4.8);
    }

    @Test
    void mergeUpdatesAddsAndRemovesNullFields() {
        ObjectNode existing = mapper.createObjectNode();
        existing.put("name", "Thai Villa");
        existing.put("cuisine", "thai");
        existing.put("note", "cash only");

        ObjectNode patch = mapper.createObjectNode();
        patch.put("rating", 4.9);
        patch.putNull("note");
        patch.put("uuid", "should-be-ignored");

        ObjectNode merged = Entity.merge(existing, patch);
        assertThat(merged.get("name").asText()).isEqualTo("Thai Villa");
        assertThat(merged.get("cuisine").asText()).isEqualTo("thai");
        assertThat(merged.get("rating").asDouble()).isEqualTo(4.9);
        assertThat(merged.has("note")).isFalse();
        assertThat(merged.has("uuid")).isFalse();
    }

    @Test
    void toUsergridJsonProducesCanonicalEnvelopeShape() {
        UUID id = UUID.fromString("a81b3e00-4b22-11f1-8a11-0242ac120002");
        Instant created = Instant.ofEpochMilli(1_700_000_000_000L);
        Instant modified = Instant.ofEpochMilli(1_700_000_005_000L);
        ObjectNode props = mapper.createObjectNode();
        props.put("name", "thaivilla");
        props.put("cuisine", "thai");

        Entity entity = new Entity(id, "restaurants", "restaurant", "thaivilla", 1L, created, modified, props);
        ObjectNode json = entity.toUsergridJson(mapper);

        assertThat(json.get("uuid").asText()).isEqualTo(id.toString());
        assertThat(json.get("type").asText()).isEqualTo("restaurant");
        assertThat(json.get("created").asLong()).isEqualTo(1_700_000_000_000L);
        assertThat(json.get("modified").asLong()).isEqualTo(1_700_000_005_000L);
        assertThat(json.get("name").asText()).isEqualTo("thaivilla");
        assertThat(json.get("cuisine").asText()).isEqualTo("thai");
        assertThat(json.path("metadata").path("path").asText())
                .isEqualTo("/restaurants/" + id);
    }

    @Test
    void usersNeverExposePassword() {
        ObjectMapper m = new ObjectMapper();
        ObjectNode props = m.createObjectNode();
        props.put("username", "dave");
        props.put("password", "legacy-plaintext");
        Instant now = Instant.now();
        Entity user = new Entity(UUID.randomUUID(), "users", "user", "dave", 1L, now, now, props);
        assertThat(user.toUsergridJson(m).has("password")).isFalse();
        assertThat(user.toUsergridJson(m).get("username").asText()).isEqualTo("dave");

        Entity other = new Entity(UUID.randomUUID(), "devices", "device", null, 1L, now, now, props);
        assertThat(other.toUsergridJson(m).has("password")).isTrue();
    }
}
