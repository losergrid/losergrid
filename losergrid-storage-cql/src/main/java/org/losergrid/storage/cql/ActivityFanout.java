package org.losergrid.storage.cql;

import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * Writes feed rows for the audience of an activity: the followers of a user (users with a
 * {@code following} edge to the author) or the members of a group.
 *
 * <p>Audience is read at fan-out time and written in chunks of {@link #CHUNK_SIZE}, so memory and
 * concurrent writes stay bounded however many followers exist. Every write is idempotent, so a
 * redelivered or retried fan-out is safe.
 */
public final class ActivityFanout {

    public static final int CHUNK_SIZE = 200;
    public static final String FOLLOW_VERB = "following";

    private final FeedRepository feeds;
    private final GraphRepository graph;
    private final RbacRepository rbac;

    public ActivityFanout(FeedRepository feeds, GraphRepository graph, RbacRepository rbac) {
        this.feeds = Objects.requireNonNull(feeds, "feeds");
        this.graph = Objects.requireNonNull(graph, "graph");
        this.rbac = Objects.requireNonNull(rbac, "rbac");
    }

    /**
     * Fans an activity out to its audience.
     *
     * @param sourceCollection {@code users} (audience: followers) or {@code groups} (audience: members)
     * @return the number of feed rows written
     */
    public long fanOut(UUID appId, UUID activityId, String sourceCollection, UUID sourceId) {
        long[] written = {0};
        switch (sourceCollection) {
            case "users" -> graph.streamIncomingIds(appId, sourceId, FOLLOW_VERB, "users", CHUNK_SIZE, chunk -> {
                feeds.addToFeeds(appId, chunk, activityId);
                written[0] += chunk.size();
            });
            case "groups" -> {
                List<UUID> members = rbac.listGroupUsers(appId, sourceId);
                for (int i = 0; i < members.size(); i += CHUNK_SIZE) {
                    List<UUID> chunk = members.subList(i, Math.min(members.size(), i + CHUNK_SIZE));
                    feeds.addToFeeds(appId, chunk, activityId);
                    written[0] += chunk.size();
                }
            }
            default -> throw new IllegalArgumentException("Unsupported activity source: " + sourceCollection);
        }
        return written[0];
    }
}
