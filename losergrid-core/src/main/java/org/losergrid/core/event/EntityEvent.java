package org.losergrid.core.event;

import java.util.Objects;
import java.util.UUID;

/**
 * Event published to the stream (NATS JetStream) after a successful CQL commit and
 * consumed by the indexer to keep Solr in sync.
 *
 * @param type       what happened
 * @param appId      tenant application
 * @param collection collection name, e.g. {@code restaurants}
 * @param entityId   entity timeuuid
 * @param version    monotonic per-entity version; the indexer rejects stale events
 */
public record EntityEvent(Type type, UUID appId, String collection, UUID entityId, long version) {

    public enum Type {
        ENTITY_UPSERTED("entity.upserted"),
        ENTITY_DELETED("entity.deleted"),
        EDGE_MUTATED("edge.mutated");

        private final String subject;

        Type(String subject) {
            this.subject = subject;
        }

        /** Stream subject suffix for this event type. */
        public String subject() {
            return subject;
        }
    }

    public EntityEvent {
        Objects.requireNonNull(type, "type");
        Objects.requireNonNull(appId, "appId");
        Objects.requireNonNull(collection, "collection");
        Objects.requireNonNull(entityId, "entityId");
        if (version < 0) {
            throw new IllegalArgumentException("version must be >= 0");
        }
    }
}
