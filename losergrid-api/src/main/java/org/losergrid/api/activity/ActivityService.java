package org.losergrid.api.activity;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.util.UUID;
import org.jboss.logging.Logger;
import org.losergrid.api.config.CqlStorage;
import org.losergrid.api.config.IndexingPipeline;
import org.losergrid.core.event.ActivityEvent;
import org.losergrid.core.exception.BadRequestException;
import org.losergrid.core.model.Entity;
import org.losergrid.core.model.Page;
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

    private final CqlStorage storage;
    private final IndexingPipeline indexing;
    private final ObjectMapper mapper;

    @Inject
    public ActivityService(CqlStorage storage, IndexingPipeline indexing, ObjectMapper mapper) {
        this.storage = storage;
        this.indexing = indexing;
        this.mapper = mapper;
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
        if (indexing.publishActivity(event)) {
            return;
        }
        // No NATS (or the publish failed): fan out inline so followers still get the activity.
        try {
            storage.activityFanout().fanOut(appId, activityId, source.collection(), source.uuid());
        } catch (RuntimeException e) {
            LOG.errorf(e, "Inline activity fan-out failed for activity %s", activityId);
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
