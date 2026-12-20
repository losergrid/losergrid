package org.losergrid.search;

/** Counts returned by a batch indexing operation. */
public record IndexBatchResult(int upserted, int deleted, int skippedStale) {
}
