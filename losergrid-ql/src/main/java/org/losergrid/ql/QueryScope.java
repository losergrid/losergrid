package org.losergrid.ql;

import java.util.Objects;
import java.util.UUID;
import org.losergrid.core.model.CollectionNames;

/**
 * Tenant, collection, or graph-edge scope enforced on every compiled Solr query.
 */
public sealed interface QueryScope
        permits QueryScope.CollectionScope, QueryScope.OutgoingEdgeScope, QueryScope.IncomingEdgeScope {

    UUID appId();

    static QueryScope collection(UUID appId, String rawCollection) {
        return new CollectionScope(appId, CollectionNames.normalizeCollection(rawCollection));
    }

    static QueryScope outgoingEdges(UUID appId, UUID srcEntityId, String rawVerb) {
        return new OutgoingEdgeScope(appId, srcEntityId, CollectionNames.normalizeVerb(rawVerb));
    }

    static QueryScope incomingEdges(UUID appId, UUID dstEntityId, String rawVerb) {
        return new IncomingEdgeScope(appId, dstEntityId, CollectionNames.normalizeVerb(rawVerb));
    }

    record CollectionScope(UUID appId, String collection) implements QueryScope {
        public CollectionScope {
            Objects.requireNonNull(appId, "appId");
            Objects.requireNonNull(collection, "collection");
        }
    }

    record OutgoingEdgeScope(UUID appId, UUID srcEntityId, String verb) implements QueryScope {
        public OutgoingEdgeScope {
            Objects.requireNonNull(appId, "appId");
            Objects.requireNonNull(srcEntityId, "srcEntityId");
            Objects.requireNonNull(verb, "verb");
        }
    }

    record IncomingEdgeScope(UUID appId, UUID dstEntityId, String verb) implements QueryScope {
        public IncomingEdgeScope {
            Objects.requireNonNull(appId, "appId");
            Objects.requireNonNull(dstEntityId, "dstEntityId");
            Objects.requireNonNull(verb, "verb");
        }
    }
}
