package org.losergrid.search;

import java.time.Instant;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import org.losergrid.core.model.Entity;

/**
 * Engine-neutral document built from a canonical Cassandra {@link Entity} and its graph edges.
 *
 * <p>{@code flattenedFields} carries property entries keyed by {@code p.<path>_<suffix>} as produced
 * by {@link org.losergrid.core.index.JsonFlattener}.
 */
public record IndexDocument(
        UUID appId,
        String collection,
        UUID entityId,
        String type,
        long version,
        Instant created,
        Instant modified,
        Map<String, Object> flattenedFields,
        List<String> edgesIn,
        List<String> edgesOut) {

    public IndexDocument {
        Objects.requireNonNull(appId, "appId");
        Objects.requireNonNull(collection, "collection");
        Objects.requireNonNull(entityId, "entityId");
        Objects.requireNonNull(type, "type");
        Objects.requireNonNull(created, "created");
        Objects.requireNonNull(modified, "modified");
        flattenedFields = flattenedFields == null
                ? Map.of()
                : Collections.unmodifiableMap(new LinkedHashMap<>(flattenedFields));
        edgesIn = edgesIn == null ? List.of() : List.copyOf(edgesIn);
        edgesOut = edgesOut == null ? List.of() : List.copyOf(edgesOut);
    }

    public static IndexDocument fromEntity(
            UUID appId,
            Entity entity,
            Map<String, Object> flattenedFields,
            List<String> edgesIn,
            List<String> edgesOut) {
        Objects.requireNonNull(entity, "entity");
        return new IndexDocument(
                appId,
                entity.collection(),
                entity.uuid(),
                entity.type(),
                entity.version(),
                entity.created(),
                entity.modified(),
                flattenedFields,
                edgesIn,
                edgesOut);
    }

    public IndexDocumentId id() {
        return new IndexDocumentId(appId, entityId);
    }
}
