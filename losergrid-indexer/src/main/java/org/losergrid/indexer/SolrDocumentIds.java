package org.losergrid.indexer;

import java.util.UUID;

/**
 * Solr document id conventions.
 *
 * <p>Ids use SolrCloud's compositeId router syntax ({@code appId!entityId}) so every
 * document for an application lands on the same shard.
 */
public final class SolrDocumentIds {

    /** Separator understood by Solr's compositeId router. */
    public static final char ROUTE_SEPARATOR = '!';

    private SolrDocumentIds() {
    }

    public static String of(UUID appId, UUID entityId) {
        return appId.toString() + ROUTE_SEPARATOR + entityId;
    }

    /** Routing prefix for queries scoped to one app ({@code _route_} parameter). */
    public static String route(UUID appId) {
        return appId.toString() + ROUTE_SEPARATOR;
    }
}
