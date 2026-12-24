package org.losergrid.search.opensearch;

import java.util.Locale;
import java.util.Objects;
import java.util.UUID;
import org.losergrid.search.IndexDocumentId;

/** OpenSearch document and per-application index naming conventions. */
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

    public static String normalizePrefix(String indexPrefix) {
        Objects.requireNonNull(indexPrefix, "indexPrefix");
        String normalized = indexPrefix.trim().toLowerCase(Locale.ROOT);
        if (normalized.isEmpty()) {
            throw new IllegalArgumentException("indexPrefix must not be blank");
        }
        return normalized;
    }

    public static String indexName(String indexPrefix, UUID appId) {
        Objects.requireNonNull(appId, "appId");
        return normalizePrefix(indexPrefix) + "-" + appId.toString().toLowerCase(Locale.ROOT);
    }
}
