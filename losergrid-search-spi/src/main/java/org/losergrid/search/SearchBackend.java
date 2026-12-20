package org.losergrid.search;

/**
 * Pluggable search and indexing backend for Losergrid.
 *
 * <p>Cassandra remains the only source of truth; every {@link SearchBackend} maintains a derived
 * index that can be wiped and rebuilt from Cassandra at any time.
 */
public interface SearchBackend extends AutoCloseable {

    /** Short lowercase identifier used in configuration, health checks, and metric tags (e.g. {@code solr}). */
    String name();

    SearchIndexer indexer();

    SearchQueryEngine queryEngine();

    SearchHealth health();

    @Override
    void close();
}
