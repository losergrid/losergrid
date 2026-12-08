package org.losergrid.core.event;

import java.util.Objects;
import java.util.UUID;

/**
 * Published after an activity is stored; the activity fan-out consumer writes feed rows for the
 * audience of the source (followers of a user, members of a group).
 *
 * @param appId            tenant application
 * @param activityId       activity entity timeuuid
 * @param sourceCollection {@code users} or {@code groups}
 * @param sourceId         the posting user or group
 */
public record ActivityEvent(UUID appId, UUID activityId, String sourceCollection, UUID sourceId) {

    public ActivityEvent {
        Objects.requireNonNull(appId, "appId");
        Objects.requireNonNull(activityId, "activityId");
        Objects.requireNonNull(sourceCollection, "sourceCollection");
        Objects.requireNonNull(sourceId, "sourceId");
    }
}
