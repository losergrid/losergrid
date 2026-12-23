package org.losergrid.search.opensearch;

import java.util.UUID;
import org.losergrid.search.IndexDocumentId;

/** OpenSearch document id conventions ({@code appId!entityId}). */
public final class OpenSearchDocumentIds {

    public static final char SEPARATOR = '!';

    private OpenSearchDocumentIds() {
    }

    public static String of(UUID appId, UUID entityId) {
        return appId.toString() + SEPARATOR + entityId;
    }

    public static String of(IndexDocumentId id) {
        return of(id.appId(), id.entityId());
    }
}
