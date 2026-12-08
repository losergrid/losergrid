package org.losergrid.storage.cql;

import com.datastax.oss.driver.api.core.CqlIdentifier;
import com.datastax.oss.driver.api.core.CqlSession;
import com.datastax.oss.driver.api.core.cql.AsyncResultSet;
import com.datastax.oss.driver.api.core.cql.BoundStatement;
import com.datastax.oss.driver.api.core.cql.PreparedStatement;
import com.datastax.oss.driver.api.core.cql.ResultSet;
import com.datastax.oss.driver.api.core.cql.Row;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import org.losergrid.core.exception.BadRequestException;
import org.losergrid.core.model.Entity;
import org.losergrid.core.model.Page;

/**
 * Activity-stream indexes: activities by source (user or group) and materialized per-user feeds.
 *
 * <p>Both tables are keyed {@code ((app_id, owner), activity_id DESC)} where {@code activity_id} is
 * the activity entity's timeuuid, so reads are newest first and every write is idempotent.
 * Rows may dangle (the activity or its owner was deleted); reads skip activities that no longer exist.
 */
public final class FeedRepository {

    /** Collection that holds activity entities. */
    public static final String ACTIVITIES = "activities";

    private final CqlSession session;
    private final EntityRepository entities;

    private final PreparedStatement insertSource;
    private final PreparedStatement selectSource;
    private final PreparedStatement deleteSource;
    private final PreparedStatement insertFeed;
    private final PreparedStatement selectFeed;
    private final PreparedStatement deleteFeed;

    public FeedRepository(CqlSession session, String keyspace, EntityRepository entities) {
        this.session = Objects.requireNonNull(session, "session");
        this.entities = Objects.requireNonNull(entities, "entities");
        String ks = CqlIdentifier.fromInternal(Objects.requireNonNull(keyspace, "keyspace")).asCql(true);
        this.insertSource = session.prepare("INSERT INTO " + ks
                + ".activities_by_source (app_id, source_id, activity_id) VALUES (?, ?, ?)");
        this.selectSource = session.prepare("SELECT activity_id FROM " + ks
                + ".activities_by_source WHERE app_id = ? AND source_id = ?");
        this.deleteSource = session.prepare("DELETE FROM " + ks
                + ".activities_by_source WHERE app_id = ? AND source_id = ?");
        this.insertFeed = session.prepare("INSERT INTO " + ks
                + ".feed_entries (app_id, owner_id, activity_id) VALUES (?, ?, ?)");
        this.selectFeed = session.prepare("SELECT activity_id FROM " + ks
                + ".feed_entries WHERE app_id = ? AND owner_id = ?");
        this.deleteFeed = session.prepare("DELETE FROM " + ks
                + ".feed_entries WHERE app_id = ? AND owner_id = ?");
    }

    /** Records an activity as posted by a user or group. Idempotent. */
    public void addToSource(UUID appId, UUID sourceId, UUID activityId) {
        session.execute(insertSource.bind(appId, sourceId, activityId));
    }

    /** Adds one feed row for {@code ownerId}. Idempotent. */
    public void addToFeed(UUID appId, UUID ownerId, UUID activityId) {
        session.execute(insertFeed.bind(appId, ownerId, activityId));
    }

    /** Adds feed rows for many owners, running the writes concurrently. Idempotent. */
    public void addToFeeds(UUID appId, Collection<UUID> ownerIds, UUID activityId) {
        List<CompletableFuture<AsyncResultSet>> pending = new ArrayList<>(ownerIds.size());
        for (UUID owner : ownerIds) {
            CompletionStage<AsyncResultSet> stage =
                    session.executeAsync(insertFeed.bind(appId, owner, activityId));
            pending.add(stage.toCompletableFuture());
        }
        CompletableFuture.allOf(pending.toArray(CompletableFuture[]::new)).join();
    }

    /** Activities posted by a user or group, newest first. */
    public Page<Entity> listBySource(UUID appId, UUID sourceId, int limit, String cursor) {
        return list(selectSource.bind(appId, sourceId), appId, limit, cursor);
    }

    /** The user's feed, newest first. */
    public Page<Entity> listFeed(UUID appId, UUID ownerId, int limit, String cursor) {
        return list(selectFeed.bind(appId, ownerId), appId, limit, cursor);
    }

    /** Removes a deleted user's or group's own index rows. Rows in other feeds are left to dangle. */
    public void deleteOwner(UUID appId, UUID ownerId) {
        session.execute(deleteSource.bind(appId, ownerId));
        session.execute(deleteFeed.bind(appId, ownerId));
    }

    private Page<Entity> list(BoundStatement base, UUID appId, int limit, String cursor) {
        if (limit < 1 || limit > EntityRepository.MAX_PAGE_SIZE) {
            throw new BadRequestException("invalid_limit",
                    "limit must be between 1 and " + EntityRepository.MAX_PAGE_SIZE);
        }
        byte[] state = (cursor != null && !cursor.isBlank()) ? EdgeCursor.decode(cursor) : null;
        List<Entity> items = new ArrayList<>(limit);
        String next = null;
        while (items.size() < limit) {
            BoundStatement stmt = base.setPageSize(limit - items.size());
            if (state != null) {
                stmt = stmt.setPagingState(ByteBuffer.wrap(state));
            }
            ResultSet rs = session.execute(stmt);
            int avail = rs.getAvailableWithoutFetching();
            for (int i = 0; i < avail; i++) {
                Row row = rs.one();
                UUID id = row == null ? null : row.getUuid("activity_id");
                if (id != null) {
                    entities.findById(appId, ACTIVITIES, id).ifPresent(items::add);
                }
            }
            ByteBuffer nextState = rs.getExecutionInfo().getPagingState();
            if (nextState == null || !nextState.hasRemaining()) {
                state = null;
                break;
            }
            ByteBuffer dup = nextState.duplicate();
            state = new byte[dup.remaining()];
            dup.get(state);
        }
        if (state != null) {
            ResultSet probe = session.execute(base.setPageSize(1).setPagingState(ByteBuffer.wrap(state)));
            if (probe.getAvailableWithoutFetching() > 0) {
                next = EdgeCursor.encode(state);
            }
        }
        return new Page<>(items, next);
    }
}
