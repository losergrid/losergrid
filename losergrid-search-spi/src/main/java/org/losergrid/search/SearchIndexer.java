package org.losergrid.search;

import java.util.List;
import java.util.UUID;

/** Write-side SPI implemented by each search backend (Solr, OpenSearch, etc.). */
public interface SearchIndexer {

    /**
     * Upserts documents with version guard: any document whose incoming version is strictly older
     * than the version already indexed must be skipped and counted in {@link IndexBatchResult#skippedStale()}.
     */
    IndexBatchResult upsertBatch(List<IndexDocument> docs, boolean sync);

    /**
     * Unconditionally indexes a batch during a full application re-index (after {@link #deleteApp}).
     */
    int upsertReindexBatch(List<IndexDocument> docs);

    /** Deletes documents by id; returns the count of deleted document ids submitted. */
    int deleteBatch(List<IndexDocumentId> ids, boolean sync);

    /** Deletes all indexed documents belonging to {@code appId}. */
    void deleteApp(UUID appId);

    /** Makes recent writes visible for search (soft commit / refresh). */
    void commit();
}
