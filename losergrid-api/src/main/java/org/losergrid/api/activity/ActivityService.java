package org.losergrid.api.activity;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.time.Duration;
import java.util.UUID;
import java.util.function.Predicate;
import org.jboss.logging.Logger;
import org.losergrid.api.config.CqlStorage;
import org.losergrid.api.config.IndexingPipeline;
import org.losergrid.core.event.ActivityEvent;
import org.losergrid.core.exception.BadRequestException;
import org.losergrid.core.exception.ServiceUnavailableException;
import org.losergrid.core.model.Entity;
import org.losergrid.core.model.Page;
import org.losergrid.indexer.Telemetry;
import org.losergrid.storage.cql.FeedRepository;

/**
 * Usergrid-compatible activities and feeds for users and groups.
 *
 * <p>Posting is write-through for the author and asynchronous for everyone else: the activity
 * entity, the source index row and the author's own feed row are written before the call returns;
 * feed rows for followers (or group members) are written by the fan-out consumer after the NATS
 * event, so they appear eventually.
 */
@ApplicationScoped
public class ActivityService {

    private static final Logger LOG = Logger.getLogger(ActivityService.class);

    /** Edge verb linking a user or group to the activities it posted. */
    public static final String ACTIVITIES = "activities";
    public static final String FEED = "feed";
    static final int RETRY_ATTEMPTS = 3;

    private final CqlStorage storage;
    private final IndexingPipeline indexing;
    private final ObjectMapper mapper;
    private final Telemetry telemetry;
    private final Duration retryPause;

    @Inject
    public ActivityService(CqlStorage storage, IndexingPipeline indexing, ObjectMapper mapper,
                           Telemetry telemetry) {
        this(storage, indexing, mapper, telemetry, Duration.ofMillis(100));
    }

    ActivityService(CqlStorage storage, IndexingPipeline indexing, ObjectMapper mapper,
                    Telemetry telemetry, Duration retryPause) {
        this.storage = storage;
        this.indexing = indexing;
        this.mapper = mapper;
        this.telemetry = telemetry;
        this.retryPause = retryPause;
    }

    /** True for the collections that own activities and feeds. */
    public static boolean isSource(String collection) {
        return "users".equals(collection) || "groups".equals(collection);
    }

    /** Builds the stored activity from a request body, adding the default actor and publish time. */
    ObjectNode prepare(Entity source, JsonNode body) {
        if (body == null || !body.isObject()) {
            throw new BadRequestException("invalid_request", "Request body must be a JSON object");
        }
        ObjectNode activity = ((ObjectNode) body).deepCopy();
        if (!activity.hasNonNull("verb") || activity.get("verb").asText().isBlank()) {
            throw new BadRequestException("invalid_request", "An activity must have a 'verb'");
        }
        if (!activity.hasNonNull("actor") || !activity.get("actor").isObject()) {
            activity.set("actor", defaultActor(source));
        }
        if (!activity.hasNonNull("published")) {
            activity.put("published", System.currentTimeMillis());
        }
        return activity;
    }

    /** Usergrid's actor shape, taken from the posting user or group. */
    ObjectNode defaultActor(Entity source) {
        ObjectNode actor = mapper.createObjectNode();
        boolean user = "users".equals(source.collection());
        actor.put("objectType", user ? "person" : "group");
        actor.put("entityType", user ? "user" : "group");
        actor.put("uuid", source.uuid().toString());
        ObjectNode p = source.properties();
        String display = text(p, "name");
        if (display == null) {
            display = text(p, "title");
        }
        if (display == null) {
            display = text(p, user ? "username" : "path");
        }
        if (display == null) {
            display = source.uuid().toString();
        }
        actor.put("displayName", display);
        if (user) {
            copy(p, actor, "username");
            copy(p, actor, "email");
            String picture = text(p, "picture");
            if (picture != null) {
                actor.putObject("image").put("url", picture);
            }
        } else {
            copy(p, actor, "path");
        }
        return actor;
    }

    /**
     * Stores an activity for a user or group and starts the fan-out.
     *
     * @return the stored activity entity
     */
    public Entity post(java.util.UUID appId, Entity source, JsonNode body, boolean sync) {
        ObjectNode input = prepare(source, body);
        Entity activity = storage.entities().create(appId, FeedRepository.ACTIVITIES, input);
        FeedRepository feeds = storage.feeds();
        feeds.addToSource(appId, source.uuid(), activity.uuid());
        if ("users".equals(source.collection())) {
            feeds.addToFeed(appId, source.uuid(), activity.uuid());
        }
        storage.graph().connect(appId, source, ACTIVITIES, activity);
        indexing.publishUpsert(appId, FeedRepository.ACTIVITIES, activity.uuid(), activity.version(), sync);
        indexing.publishEdgeMutated(appId, source, activity);
        fanOut(appId, activity.uuid(), source);
        return activity;
    }

    private void fanOut(UUID appId, UUID activityId, Entity source) {
        ActivityEvent event = new ActivityEvent(appId, activityId, source.collection(), source.uuid());
        deliver(event, indexing.isNatsEnabled(), indexing::publishActivity,
                () -> storage.activityFanout().fanOut(appId, activityId, source.collection(), source.uuid()));
    }

    /**
     * Gets an activity to its audience, or fails loudly.
     *
     * <p>The normal path publishes the event for the fan-out consumer. If the publish fails, it is
     * retried; if it still fails, the fan-out runs inline (it is idempotent, so a retry or a later
     * consumer delivery is harmless), also with retries. If every attempt fails the request fails
     * with 503 instead of reporting success for fan-out work that was lost. The activity and the
     * author's own feed row are already stored, so the error tells the client not to repost.
     * When NATS is disabled, inline fan-out is the intended path.
     */
    void deliver(ActivityEvent event, boolean natsEnabled, Predicate<ActivityEvent> publish, Runnable inline) {
        if (natsEnabled) {
            for (int attempt = 1; attempt <= RETRY_ATTEMPTS; attempt++) {
                if (publish.test(event)) {
                    return;
                }
                pause(attempt);
            }
        }
        RuntimeException last = null;
        for (int attempt = 1; attempt <= RETRY_ATTEMPTS; attempt++) {
            try {
                inline.run();
                telemetry.activityInline(true);
                return;
            } catch (RuntimeException e) {
                last = e;
                LOG.warnf(e, "Inline activity fan-out failed for activity %s (attempt %d of %d)",
                        event.activityId(), attempt, RETRY_ATTEMPTS);
                pause(attempt);
            }
        }
        telemetry.activityInline(false);
        LOG.errorf(last, "Activity %s was stored but its fan-out could not be delivered", event.activityId());
        throw new ServiceUnavailableException("activity_fanout_unavailable",
                "Activity " + event.activityId() + " was stored but could not be delivered to followers; "
                        + "do not repost it, try again later", last);
    }

    private void pause(int attempt) {
        if (retryPause.isZero() || attempt >= RETRY_ATTEMPTS) {
            return;
        }
        try {
            Thread.sleep(retryPause.toMillis() * attempt);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /** Activities posted by the user or group, newest first. */
    public Page<Entity> activities(UUID appId, Entity source, int limit, String cursor) {
        return storage.feeds().listBySource(appId, source.uuid(), limit, cursor);
    }

    /**
     * The feed: for a user, own activities plus those of followed users and joined groups; for a
     * group, the group's own activities.
     */
    public Page<Entity> feed(UUID appId, Entity source, int limit, String cursor) {
        if ("users".equals(source.collection())) {
            return storage.feeds().listFeed(appId, source.uuid(), limit, cursor);
        }
        return storage.feeds().listBySource(appId, source.uuid(), limit, cursor);
    }

    /** Removes the deleted user's or group's index rows. Rows in other users' feeds dangle. */
    public void cleanup(UUID appId, UUID ownerId) {
        storage.feeds().deleteOwner(appId, ownerId);
    }

    private static String text(ObjectNode node, String field) {
        JsonNode v = node.get(field);
        return v != null && v.isTextual() && !v.asText().isBlank() ? v.asText() : null;
    }

    private static void copy(ObjectNode from, ObjectNode to, String field) {
        String v = text(from, field);
        if (v != null) {
            to.put(field, v);
        }
    }
}
