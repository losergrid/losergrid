package org.losergrid.storage.cql;

import com.datastax.oss.driver.api.core.CqlIdentifier;
import com.datastax.oss.driver.api.core.CqlSession;
import com.datastax.oss.driver.api.core.cql.BatchStatement;
import com.datastax.oss.driver.api.core.cql.BoundStatement;
import com.datastax.oss.driver.api.core.cql.DefaultBatchType;
import com.datastax.oss.driver.api.core.cql.PreparedStatement;
import com.datastax.oss.driver.api.core.cql.ResultSet;
import com.datastax.oss.driver.api.core.cql.Row;
import com.datastax.oss.driver.api.core.uuid.Uuids;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import org.losergrid.core.exception.BadRequestException;
import org.losergrid.core.model.CollectionNames;
import org.losergrid.core.model.Entity;
import org.losergrid.core.model.GraphEdge;
import org.losergrid.core.model.Page;

/**
 * Pure CQL repository for directed property-graph edges with dual-write consistency,
 * idempotent LWT edge claims, cursor pagination, and cascade cleanup on entity deletion.
 */
public final class GraphRepository {

    private final CqlSession session;
    private final EntityRepository entities;

    private final PreparedStatement claimEdgeLookup;
    private final PreparedStatement selectEdgeLookup;
    private final PreparedStatement deleteEdgeLookup;

    private final PreparedStatement insertEdgeOut;
    private final PreparedStatement deleteSingleEdgeOut;
    private final PreparedStatement deletePartitionEdgeOut;
    private final PreparedStatement selectEdgesOut;
    private final PreparedStatement selectEdgesOutForCleanup;

    private final PreparedStatement insertEdgeIn;
    private final PreparedStatement deleteSingleEdgeIn;
    private final PreparedStatement deletePartitionEdgeIn;
    private final PreparedStatement selectEdgesIn;
    private final PreparedStatement selectEdgesInForCleanup;

    private final PreparedStatement insertEntityEdgeType;
    private final PreparedStatement selectEntityEdgeTypes;
    private final PreparedStatement deleteEntityEdgeTypes;
    private final PreparedStatement deleteLookupPartition;
    private final PreparedStatement selectEdgeTypesByDirection;
    private final PreparedStatement probeEdgeOut;
    private final PreparedStatement probeEdgeIn;

    public GraphRepository(CqlSession session, String keyspace, EntityRepository entities) {
        this.session = Objects.requireNonNull(session, "session");
        this.entities = Objects.requireNonNull(entities, "entities");
        String ks = CqlIdentifier.fromInternal(Objects.requireNonNull(keyspace, "keyspace")).asCql(true);

        this.claimEdgeLookup = session.prepare(
                "INSERT INTO " + ks + ".graph_edges_lookup "
                        + "(app_id, src_entity_id, edge_type, dst_entity_id, created_id, src_collection, dst_collection) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?) IF NOT EXISTS");
        this.selectEdgeLookup = session.prepare(
                "SELECT created_id FROM " + ks + ".graph_edges_lookup "
                        + "WHERE app_id = ? AND src_entity_id = ? AND edge_type = ? AND dst_entity_id = ?");
        this.deleteEdgeLookup = session.prepare(
                "DELETE FROM " + ks + ".graph_edges_lookup "
                        + "WHERE app_id = ? AND src_entity_id = ? AND edge_type = ? AND dst_entity_id = ?");
        this.deleteLookupPartition = session.prepare(
                "DELETE FROM " + ks + ".graph_edges_lookup "
                        + "WHERE app_id = ? AND src_entity_id = ? AND edge_type = ?");

        this.insertEdgeOut = session.prepare(
                "INSERT INTO " + ks + ".graph_edges_out "
                        + "(app_id, src_entity_id, edge_type, created_id, dst_entity_id, dst_collection) "
                        + "VALUES (?, ?, ?, ?, ?, ?)");
        this.deleteSingleEdgeOut = session.prepare(
                "DELETE FROM " + ks + ".graph_edges_out "
                        + "WHERE app_id = ? AND src_entity_id = ? AND edge_type = ? AND created_id = ? AND dst_entity_id = ?");
        this.deletePartitionEdgeOut = session.prepare(
                "DELETE FROM " + ks + ".graph_edges_out "
                        + "WHERE app_id = ? AND src_entity_id = ? AND edge_type = ?");
        this.selectEdgesOut = session.prepare(
                "SELECT dst_entity_id, dst_collection FROM " + ks + ".graph_edges_out "
                        + "WHERE app_id = ? AND src_entity_id = ? AND edge_type = ?");
        this.selectEdgesOutForCleanup = session.prepare(
                "SELECT created_id, dst_entity_id FROM " + ks + ".graph_edges_out "
                        + "WHERE app_id = ? AND src_entity_id = ? AND edge_type = ?");

        this.insertEdgeIn = session.prepare(
                "INSERT INTO " + ks + ".graph_edges_in "
                        + "(app_id, dst_entity_id, edge_type, created_id, src_entity_id, src_collection) "
                        + "VALUES (?, ?, ?, ?, ?, ?)");
        this.deleteSingleEdgeIn = session.prepare(
                "DELETE FROM " + ks + ".graph_edges_in "
                        + "WHERE app_id = ? AND dst_entity_id = ? AND edge_type = ? AND created_id = ? AND src_entity_id = ?");
        this.deletePartitionEdgeIn = session.prepare(
                "DELETE FROM " + ks + ".graph_edges_in "
                        + "WHERE app_id = ? AND dst_entity_id = ? AND edge_type = ?");
        this.selectEdgesIn = session.prepare(
                "SELECT src_entity_id, src_collection FROM " + ks + ".graph_edges_in "
                        + "WHERE app_id = ? AND dst_entity_id = ? AND edge_type = ?");
        this.selectEdgesInForCleanup = session.prepare(
                "SELECT created_id, src_entity_id FROM " + ks + ".graph_edges_in "
                        + "WHERE app_id = ? AND dst_entity_id = ? AND edge_type = ?");

        this.insertEntityEdgeType = session.prepare(
                "INSERT INTO " + ks + ".entity_edge_types (app_id, entity_id, direction, edge_type) VALUES (?, ?, ?, ?)");
        this.selectEntityEdgeTypes = session.prepare(
                "SELECT direction, edge_type FROM " + ks + ".entity_edge_types WHERE app_id = ? AND entity_id = ?");
        this.selectEdgeTypesByDirection = session.prepare(
                "SELECT edge_type FROM " + ks + ".entity_edge_types "
                        + "WHERE app_id = ? AND entity_id = ? AND direction = ? LIMIT ?");
        this.probeEdgeOut = session.prepare(
                "SELECT created_id FROM " + ks + ".graph_edges_out "
                        + "WHERE app_id = ? AND src_entity_id = ? AND edge_type = ? LIMIT 1");
        this.probeEdgeIn = session.prepare(
                "SELECT created_id FROM " + ks + ".graph_edges_in "
                        + "WHERE app_id = ? AND dst_entity_id = ? AND edge_type = ? LIMIT 1");
        this.deleteEntityEdgeTypes = session.prepare(
                "DELETE FROM " + ks + ".entity_edge_types WHERE app_id = ? AND entity_id = ?");
    }

    /** Creates or re-asserts a directed edge idempotently. */
    public GraphEdge connect(UUID appId, Entity src, String rawVerb, Entity dst) {
        Objects.requireNonNull(appId, "appId");
        Objects.requireNonNull(src, "src");
        Objects.requireNonNull(dst, "dst");
        String verb = CollectionNames.normalizeVerb(rawVerb);

        UUID candidateCreatedId = Uuids.timeBased();
        ResultSet claimRs = session.execute(claimEdgeLookup.bind(
                appId,
                src.uuid(),
                verb,
                dst.uuid(),
                candidateCreatedId,
                src.collection(),
                dst.collection()));

        UUID createdId;
        if (claimRs.wasApplied()) {
            createdId = candidateCreatedId;
        } else {
            Row existing = claimRs.one();
            UUID existingCreatedId = (existing != null) ? existing.getUuid("created_id") : null;
            if (existingCreatedId == null) {
                Row fallback = session.execute(
                        selectEdgeLookup.bind(appId, src.uuid(), verb, dst.uuid())).one();
                existingCreatedId = (fallback != null) ? fallback.getUuid("created_id") : null;
            }
            createdId = (existingCreatedId != null) ? existingCreatedId : candidateCreatedId;
        }

        BatchStatement batch = BatchStatement.builder(DefaultBatchType.LOGGED)
                .addStatement(insertEdgeOut.bind(
                        appId, src.uuid(), verb, createdId, dst.uuid(), dst.collection()))
                .addStatement(insertEdgeIn.bind(
                        appId, dst.uuid(), verb, createdId, src.uuid(), src.collection()))
                .addStatement(insertEntityEdgeType.bind(appId, src.uuid(), "out", verb))
                .addStatement(insertEntityEdgeType.bind(appId, dst.uuid(), "in", verb))
                .build();
        session.execute(batch);

        return new GraphEdge(
                appId,
                src.uuid(),
                src.collection(),
                verb,
                dst.uuid(),
                dst.collection(),
                createdId);
    }

    /** Removes a directed edge if present; returns {@code true} if an edge existed. */
    public boolean disconnect(UUID appId, Entity src, String rawVerb, Entity dst) {
        Objects.requireNonNull(appId, "appId");
        Objects.requireNonNull(src, "src");
        Objects.requireNonNull(dst, "dst");
        String verb = CollectionNames.normalizeVerb(rawVerb);

        Row lookup = session.execute(
                selectEdgeLookup.bind(appId, src.uuid(), verb, dst.uuid())).one();
        if (lookup == null) {
            return false;
        }
        UUID createdId = lookup.getUuid("created_id");
        if (createdId == null) {
            return false;
        }

        BatchStatement batch = BatchStatement.builder(DefaultBatchType.LOGGED)
                .addStatement(deleteSingleEdgeOut.bind(appId, src.uuid(), verb, createdId, dst.uuid()))
                .addStatement(deleteSingleEdgeIn.bind(appId, dst.uuid(), verb, createdId, src.uuid()))
                .addStatement(deleteEdgeLookup.bind(appId, src.uuid(), verb, dst.uuid()))
                .build();
        session.execute(batch);
        return true;
    }

    public Page<Entity> listOutgoing(UUID appId, UUID srcEntityId, String rawVerb, int limit, String cursor) {
        return listEdges(appId, srcEntityId, rawVerb, limit, cursor, true);
    }

    public Page<Entity> listIncoming(UUID appId, UUID dstEntityId, String rawVerb, int limit, String cursor) {
        return listEdges(appId, dstEntityId, rawVerb, limit, cursor, false);
    }

    private Page<Entity> listEdges(
            UUID appId,
            UUID anchorEntityId,
            String rawVerb,
            int limit,
            String cursor,
            boolean outgoing) {
        Objects.requireNonNull(appId, "appId");
        Objects.requireNonNull(anchorEntityId, "anchorEntityId");
        String verb = CollectionNames.normalizeVerb(rawVerb);
        if (limit < 1 || limit > EntityRepository.MAX_PAGE_SIZE) {
            throw new BadRequestException("invalid_limit",
                    "limit must be between 1 and " + EntityRepository.MAX_PAGE_SIZE);
        }

        byte[] pagingState = (cursor != null && !cursor.isBlank()) ? EdgeCursor.decode(cursor) : null;
        PreparedStatement selectStmt = outgoing ? selectEdgesOut : selectEdgesIn;
        String idCol = outgoing ? "dst_entity_id" : "src_entity_id";
        String typeCol = outgoing ? "dst_collection" : "src_collection";

        List<Entity> hydrated = new ArrayList<>(limit);
        while (hydrated.size() < limit) {
            int remaining = limit - hydrated.size();
            BoundStatement stmt = selectStmt.bind(appId, anchorEntityId, verb).setPageSize(remaining);
            if (pagingState != null) {
                stmt = stmt.setPagingState(ByteBuffer.wrap(pagingState));
            }

            ResultSet rs = session.execute(stmt);
            int avail = rs.getAvailableWithoutFetching();
            for (int i = 0; i < avail; i++) {
                Row row = rs.one();
                if (row != null) {
                    UUID targetId = row.getUuid(idCol);
                    String targetCollection = row.getString(typeCol);
                    if (targetId != null && targetCollection != null) {
                        entities.findById(appId, targetCollection, targetId).ifPresent(hydrated::add);
                    }
                }
            }

            ByteBuffer nextState = rs.getExecutionInfo().getPagingState();
            if (nextState == null || !nextState.hasRemaining()) {
                pagingState = null;
                break;
            }
            pagingState = toBytes(nextState);
        }

        String nextCursor = null;
        if (pagingState != null) {
            ResultSet probe = session.execute(selectStmt.bind(appId, anchorEntityId, verb)
                    .setPageSize(1)
                    .setPagingState(ByteBuffer.wrap(pagingState)));
            if (probe.getAvailableWithoutFetching() > 0) {
                nextCursor = EdgeCursor.encode(pagingState);
            }
        }
        return new Page<>(hydrated, nextCursor);
    }

    /**
     * Streams the ids of entities of {@code srcCollection} that have an edge {@code verb} to
     * {@code dstEntityId}, in chunks of at most {@code chunkSize}. Reads edge rows only; nothing
     * is hydrated, so memory stays bounded by one chunk.
     */
    public void streamIncomingIds(UUID appId, UUID dstEntityId, String rawVerb, String srcCollection,
                                  int chunkSize, java.util.function.Consumer<List<UUID>> consumer) {
        Objects.requireNonNull(appId, "appId");
        Objects.requireNonNull(dstEntityId, "dstEntityId");
        Objects.requireNonNull(consumer, "consumer");
        if (chunkSize < 1) {
            throw new IllegalArgumentException("chunkSize must be >= 1");
        }
        String verb = CollectionNames.normalizeVerb(rawVerb);
        byte[] pagingState = null;
        do {
            BoundStatement stmt = selectEdgesIn.bind(appId, dstEntityId, verb).setPageSize(chunkSize);
            if (pagingState != null) {
                stmt = stmt.setPagingState(ByteBuffer.wrap(pagingState));
            }
            ResultSet rs = session.execute(stmt);
            List<UUID> chunk = new ArrayList<>(chunkSize);
            int avail = rs.getAvailableWithoutFetching();
            for (int i = 0; i < avail; i++) {
                Row row = rs.one();
                if (row != null && srcCollection.equals(row.getString("src_collection"))) {
                    UUID id = row.getUuid("src_entity_id");
                    if (id != null) {
                        chunk.add(id);
                    }
                }
            }
            if (!chunk.isEmpty()) {
                consumer.accept(chunk);
            }
            ByteBuffer next = rs.getExecutionInfo().getPagingState();
            pagingState = (next == null || !next.hasRemaining()) ? null : toBytes(next);
        } while (pagingState != null);
    }

    /**
     * Cascade-removes all outgoing and incoming edges incident to a deleted entity.
     */
    public void deleteIncidentEdges(UUID appId, UUID entityId) {
        Objects.requireNonNull(appId, "appId");
        Objects.requireNonNull(entityId, "entityId");

        List<String> outVerbs = new ArrayList<>();
        List<String> inVerbs = new ArrayList<>();
        for (Row row : session.execute(selectEntityEdgeTypes.bind(appId, entityId))) {
            String dir = row.getString("direction");
            String verb = row.getString("edge_type");
            if ("out".equals(dir)) {
                outVerbs.add(verb);
            } else if ("in".equals(dir)) {
                inVerbs.add(verb);
            }
        }

        for (String verb : outVerbs) {
            for (Row row : session.execute(selectEdgesOutForCleanup.bind(appId, entityId, verb))) {
                UUID createdId = row.getUuid("created_id");
                UUID dstId = row.getUuid("dst_entity_id");
                if (createdId != null && dstId != null) {
                    session.execute(deleteSingleEdgeIn.bind(appId, dstId, verb, createdId, entityId));
                }
            }
            session.execute(deletePartitionEdgeOut.bind(appId, entityId, verb));
            session.execute(deleteLookupPartition.bind(appId, entityId, verb));
        }

        for (String verb : inVerbs) {
            for (Row row : session.execute(selectEdgesInForCleanup.bind(appId, entityId, verb))) {
                UUID createdId = row.getUuid("created_id");
                UUID srcId = row.getUuid("src_entity_id");
                if (createdId != null && srcId != null) {
                    session.execute(deleteSingleEdgeOut.bind(appId, srcId, verb, createdId, entityId));
                    session.execute(deleteEdgeLookup.bind(appId, srcId, verb, entityId));
                }
            }
            session.execute(deletePartitionEdgeIn.bind(appId, entityId, verb));
        }

        if (!outVerbs.isEmpty() || !inVerbs.isEmpty()) {
            session.execute(deleteEntityEdgeTypes.bind(appId, entityId));
        }
    }

    /** Returns {@code "<verb>:<srcEntityId>"} tokens for every incoming edge pointing to {@code entityId}. */
    public List<String> listIncomingEdgeTokens(UUID appId, UUID entityId) {
        return listEdgeTokens(appId, entityId, "in");
    }

    /** Returns {@code "<verb>:<dstEntityId>"} tokens for every outgoing edge leaving {@code entityId}. */
    public List<String> listOutgoingEdgeTokens(UUID appId, UUID entityId) {
        return listEdgeTokens(appId, entityId, "out");
    }

    /** Distinct verbs with at least one live edge, per direction (sorted, canonical form). */
    public record EdgeVerbs(List<String> outgoing, List<String> incoming) {}

    /**
     * Returns the distinct verbs that currently have at least one edge for the entity.
     *
     * <p>Cost: one partition read of {@code entity_edge_types} per direction (at most
     * {@code maxVerbsPerDirection} rows) plus one {@code LIMIT 1} probe per registered verb, so at
     * most {@code 2 + 2 * maxVerbsPerDirection} single-partition queries, independent of edge fan-out.
     * The registry is never pruned on disconnect, so each verb is probed to drop verbs with no
     * remaining edges. Limitation: if more than {@code maxVerbsPerDirection} verbs were ever
     * registered, verbs beyond the cap (in alphabetical order) are not reported.
     */
    public EdgeVerbs listEdgeVerbs(UUID appId, UUID entityId, int maxVerbsPerDirection) {
        Objects.requireNonNull(appId, "appId");
        Objects.requireNonNull(entityId, "entityId");
        if (maxVerbsPerDirection < 1) {
            throw new IllegalArgumentException("maxVerbsPerDirection must be >= 1");
        }
        return new EdgeVerbs(
                liveVerbs(appId, entityId, "out", probeEdgeOut, maxVerbsPerDirection),
                liveVerbs(appId, entityId, "in", probeEdgeIn, maxVerbsPerDirection));
    }

    private List<String> liveVerbs(UUID appId, UUID entityId, String direction, PreparedStatement probe, int max) {
        List<String> verbs = new ArrayList<>();
        for (Row row : session.execute(selectEdgeTypesByDirection.bind(appId, entityId, direction, max))) {
            String verb = row.getString("edge_type");
            if (verb != null && session.execute(probe.bind(appId, entityId, verb)).one() != null) {
                verbs.add(verb);
            }
        }
        return List.copyOf(verbs);
    }

    private List<String> listEdgeTokens(UUID appId, UUID entityId, String targetDirection) {
        Objects.requireNonNull(appId, "appId");
        Objects.requireNonNull(entityId, "entityId");
        boolean outgoing = "out".equals(targetDirection);
        PreparedStatement stmt = outgoing ? selectEdgesOutForCleanup : selectEdgesInForCleanup;
        String idCol = outgoing ? "dst_entity_id" : "src_entity_id";

        List<String> tokens = new ArrayList<>();
        for (Row typeRow : session.execute(selectEntityEdgeTypes.bind(appId, entityId))) {
            if (!targetDirection.equals(typeRow.getString("direction"))) {
                continue;
            }
            String verb = typeRow.getString("edge_type");
            if (verb == null) {
                continue;
            }
            for (Row edgeRow : session.execute(stmt.bind(appId, entityId, verb))) {
                UUID peerId = edgeRow.getUuid(idCol);
                if (peerId != null) {
                    tokens.add(verb + ":" + peerId);
                }
            }
        }
        return List.copyOf(tokens);
    }

    private static byte[] toBytes(ByteBuffer buf) {
        ByteBuffer dup = buf.duplicate();
        byte[] bytes = new byte[dup.remaining()];
        dup.get(bytes);
        return bytes;
    }
}
