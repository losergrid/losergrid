package org.losergrid.search;

import java.util.Objects;
import java.util.UUID;

/** Engine-neutral identifier for an indexed entity document. */
public record IndexDocumentId(UUID appId, UUID entityId) {

    public IndexDocumentId {
        Objects.requireNonNull(appId, "appId");
        Objects.requireNonNull(entityId, "entityId");
    }
}
