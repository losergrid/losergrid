package org.losergrid.search;

import java.util.Objects;
import java.util.UUID;

/** Reference to an indexed entity returned by a search backend for Cassandra hydration. */
public record EntityRef(String collection, UUID entityId) {

    public EntityRef {
        Objects.requireNonNull(collection, "collection");
        Objects.requireNonNull(entityId, "entityId");
    }
}
