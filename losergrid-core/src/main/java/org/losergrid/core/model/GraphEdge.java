package org.losergrid.core.model;

import java.util.Objects;
import java.util.UUID;

/**
 * Directed edge between two entities in the same tenant application.
 */
public record GraphEdge(
        UUID appId,
        UUID srcEntityId,
        String srcCollection,
        String edgeType,
        UUID dstEntityId,
        String dstCollection,
        UUID createdId) {

    public GraphEdge {
        Objects.requireNonNull(appId, "appId");
        Objects.requireNonNull(srcEntityId, "srcEntityId");
        Objects.requireNonNull(srcCollection, "srcCollection");
        Objects.requireNonNull(edgeType, "edgeType");
        Objects.requireNonNull(dstEntityId, "dstEntityId");
        Objects.requireNonNull(dstCollection, "dstCollection");
        Objects.requireNonNull(createdId, "createdId");
    }
}
