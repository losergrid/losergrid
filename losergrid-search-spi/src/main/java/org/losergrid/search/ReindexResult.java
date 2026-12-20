package org.losergrid.search;

import java.util.Objects;
import java.util.UUID;

/** Summary of a full application re-index from Cassandra. */
public record ReindexResult(UUID appId, int collections, long indexed, long durationMs) {

    public ReindexResult {
        Objects.requireNonNull(appId, "appId");
    }
}
