package org.losergrid.core.model;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.time.Instant;
import java.util.Iterator;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * Canonical stored entity with system metadata separated from arbitrary JSON properties.
 */
public record Entity(
        UUID uuid,
        String collection,
        String type,
        String uniqueName,
        long version,
        Instant created,
        Instant modified,
        ObjectNode properties) {

    /** System-managed top-level fields stripped from user-supplied JSON payloads. */
    public static final Set<String> RESERVED_FIELDS = Set.of("uuid", "type", "created", "modified", "metadata");

    /**
     * Secret fields that are never returned, per collection. Passwords are hashed into a separate
     * table and never stored in the payload; this also hides any value written before that.
     */
    public static final Map<String, Set<String>> HIDDEN_FIELDS = Map.of("users", Set.of("password"));

    public Entity {
        Objects.requireNonNull(uuid, "uuid");
        Objects.requireNonNull(collection, "collection");
        Objects.requireNonNull(type, "type");
        Objects.requireNonNull(created, "created");
        Objects.requireNonNull(modified, "modified");
        Objects.requireNonNull(properties, "properties");
    }

    /** Returns a deep copy of {@code input} with all {@link #RESERVED_FIELDS} removed. */
    public static ObjectNode sanitize(ObjectNode input) {
        Objects.requireNonNull(input, "input");
        ObjectNode copy = input.deepCopy();
        copy.remove(RESERVED_FIELDS);
        return copy;
    }

    /**
     * Deep-copies {@code existing} and applies top-level fields from sanitized {@code patch};
     * fields mapped to JSON {@code null} are removed.
     */
    public static ObjectNode merge(ObjectNode existing, ObjectNode patch) {
        Objects.requireNonNull(existing, "existing");
        Objects.requireNonNull(patch, "patch");
        ObjectNode merged = existing.deepCopy();
        ObjectNode cleanPatch = sanitize(patch);
        Iterator<Map.Entry<String, JsonNode>> fields = cleanPatch.fields();
        while (fields.hasNext()) {
            Map.Entry<String, JsonNode> entry = fields.next();
            if (entry.getValue() == null || entry.getValue().isNull()) {
                merged.remove(entry.getKey());
            } else {
                merged.set(entry.getKey(), entry.getValue().deepCopy());
            }
        }
        return merged;
    }

    /** Formats this entity in Usergrid's canonical JSON shape. */
    public ObjectNode toUsergridJson(ObjectMapper mapper) {
        ObjectNode node = mapper.createObjectNode();
        node.put("uuid", uuid.toString());
        node.put("type", type);
        node.put("created", created.toEpochMilli());
        node.put("modified", modified.toEpochMilli());

        Set<String> hidden = HIDDEN_FIELDS.getOrDefault(collection, Set.of());
        Iterator<Map.Entry<String, JsonNode>> fields = properties.fields();
        while (fields.hasNext()) {
            Map.Entry<String, JsonNode> entry = fields.next();
            if (!RESERVED_FIELDS.contains(entry.getKey()) && !hidden.contains(entry.getKey())) {
                node.set(entry.getKey(), entry.getValue().deepCopy());
            }
        }

        ObjectNode metadata = mapper.createObjectNode();
        metadata.put("path", "/" + collection + "/" + uuid);
        node.set("metadata", metadata);
        return node;
    }
}
