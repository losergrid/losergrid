package org.losergrid.storage.cql;

import com.datastax.oss.driver.api.core.CqlIdentifier;
import com.datastax.oss.driver.api.core.CqlSession;
import com.datastax.oss.driver.api.core.cql.BoundStatement;
import com.datastax.oss.driver.api.core.cql.PreparedStatement;
import com.datastax.oss.driver.api.core.cql.ResultSet;
import com.datastax.oss.driver.api.core.cql.Row;
import com.datastax.oss.driver.api.core.cql.SimpleStatement;
import com.datastax.oss.driver.api.core.uuid.Uuids;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import org.losergrid.core.exception.BadRequestException;
import org.losergrid.core.exception.ConflictException;
import org.losergrid.core.exception.NotFoundException;
import org.losergrid.core.model.CollectionNames;
import org.losergrid.core.model.Entity;
import org.losergrid.core.model.Page;

/**
 * Pure CQL repository for schemaless entities, LWT-enforced unique keys, and bucketed collection scans.
 */
public final class EntityRepository {

    public static final int NUM_BUCKETS = 16;
    public static final int MAX_PAGE_SIZE = 1000;

    private final CqlSession session;
    private final ObjectMapper objectMapper;

    private final PreparedStatement insertEntity;
    private final PreparedStatement updateEntity;
    private final PreparedStatement selectEntityById;
    private final PreparedStatement deleteEntityById;

    private final PreparedStatement claimUniqueKey;
    private final PreparedStatement selectUniqueKey;
    private final PreparedStatement releaseUniqueKey;

    private final PreparedStatement insertMember;
    private final PreparedStatement deleteMember;
    private final PreparedStatement selectBucketMembers;
    private final PreparedStatement probeBucketMember;

    private final PreparedStatement insertAppCollection;
    private final PreparedStatement selectAppCollections;
    private final Set<String> knownCollections = ConcurrentHashMap.newKeySet();

    public EntityRepository(CqlSession session, String keyspace, ObjectMapper objectMapper) {
        this.session = Objects.requireNonNull(session, "session");
        this.objectMapper = Objects.requireNonNull(objectMapper, "objectMapper");
        CqlIdentifier ks = CqlIdentifier.fromInternal(Objects.requireNonNull(keyspace, "keyspace"));
        String ksName = ks.asCql(true);

        this.insertEntity = session.prepare(SimpleStatement.newInstance(
                "INSERT INTO entities_by_id "
                        + "(app_id, entity_id, collection, unique_name, version, payload_json, created_at, modified_at) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?, ?)")
                .setKeyspace(ks));
        this.updateEntity = session.prepare(SimpleStatement.newInstance(
                "UPDATE entities_by_id SET unique_name = ?, version = ?, payload_json = ?, modified_at = ? "
                        + "WHERE app_id = ? AND entity_id = ?")
                .setKeyspace(ks));
        this.selectEntityById = session.prepare(SimpleStatement.newInstance(
                "SELECT app_id, entity_id, collection, unique_name, version, payload_json, created_at, modified_at "
                        + "FROM entities_by_id WHERE app_id = ? AND entity_id = ?")
                .setKeyspace(ks));
        this.deleteEntityById = session.prepare(SimpleStatement.newInstance(
                "DELETE FROM entities_by_id WHERE app_id = ? AND entity_id = ?")
                .setKeyspace(ks));

        this.claimUniqueKey = session.prepare(SimpleStatement.newInstance(
                "INSERT INTO entities_by_unique_key (app_id, collection, key_name, key_value, entity_id) "
                        + "VALUES (?, ?, ?, ?, ?) IF NOT EXISTS")
                .setKeyspace(ks));
        this.selectUniqueKey = session.prepare(SimpleStatement.newInstance(
                "SELECT entity_id FROM entities_by_unique_key "
                        + "WHERE app_id = ? AND collection = ? AND key_name = ? AND key_value = ?")
                .setKeyspace(ks));
        this.releaseUniqueKey = session.prepare(SimpleStatement.newInstance(
                "DELETE FROM entities_by_unique_key "
                        + "WHERE app_id = ? AND collection = ? AND key_name = ? AND key_value = ? "
                        + "IF entity_id = ?")
                .setKeyspace(ks));

        this.insertMember = session.prepare(SimpleStatement.newInstance(
                "INSERT INTO collection_members (app_id, collection, bucket, entity_id) VALUES (?, ?, ?, ?)")
                .setKeyspace(ks));
        this.deleteMember = session.prepare(SimpleStatement.newInstance(
                "DELETE FROM collection_members WHERE app_id = ? AND collection = ? AND bucket = ? AND entity_id = ?")
                .setKeyspace(ks));
        this.selectBucketMembers = session.prepare(SimpleStatement.newInstance(
                "SELECT entity_id FROM collection_members WHERE app_id = ? AND collection = ? AND bucket = ?")
                .setKeyspace(ks));
        this.probeBucketMember = session.prepare(SimpleStatement.newInstance(
                "SELECT entity_id FROM collection_members WHERE app_id = ? AND collection = ? AND bucket = ? LIMIT 1")
                .setKeyspace(ks));

        this.insertAppCollection = session.prepare(
                "INSERT INTO " + ksName + ".app_collections (app_id, collection) VALUES (?, ?)");
        this.selectAppCollections = session.prepare(
                "SELECT collection FROM " + ksName + ".app_collections WHERE app_id = ?");
    }

    static int bucketFor(UUID entityId) {
        return Math.floorMod(entityId.hashCode(), NUM_BUCKETS);
    }

    public Entity create(UUID appId, String rawCollection, ObjectNode input) {
        Objects.requireNonNull(appId, "appId");
        Objects.requireNonNull(input, "input");
        String collection = CollectionNames.normalizeCollection(rawCollection);
        ObjectNode properties = Entity.sanitize(input);
        Map<String, String> uniqueKeys = extractUniqueKeys(collection, properties);
        String uniqueName = firstValue(uniqueKeys);

        UUID entityId = Uuids.timeBased();
        Instant now = Instant.now();
        String json = serializeJson(properties);

        List<Map.Entry<String, String>> claimed = claimKeys(appId, collection, entityId, uniqueKeys);
        try {
            session.execute(insertEntity.bind(
                    appId, entityId, collection, uniqueName, 1L, json, now, now));
            session.execute(insertMember.bind(
                    appId, collection, bucketFor(entityId), entityId));
            String collectionKey = appId + ":" + collection;
            if (knownCollections.add(collectionKey)) {
                session.execute(insertAppCollection.bind(appId, collection));
            }
        } catch (RuntimeException e) {
            releaseKeys(appId, collection, entityId, claimed);
            throw e;
        }

        return new Entity(
                entityId,
                collection,
                CollectionNames.singularize(collection),
                uniqueName,
                1L,
                now,
                now,
                properties);
    }

    public Optional<Entity> findById(UUID appId, String rawCollection, UUID entityId) {
        Objects.requireNonNull(appId, "appId");
        Objects.requireNonNull(entityId, "entityId");
        String collection = CollectionNames.normalizeCollection(rawCollection);
        if (entityId.version() != 1) {
            return Optional.empty();   // entity IDs are timeuuids; other UUIDs cannot exist (and cannot be bound)
        }

        Row row = session.execute(selectEntityById.bind(appId, entityId)).one();
        if (row == null) {
            return Optional.empty();
        }
        String rowCollection = row.getString("collection");
        if (!collection.equals(rowCollection)) {
            return Optional.empty();
        }
        return Optional.of(mapEntity(row));
    }

    /** Finds an entity by UUID alone, in whichever collection it lives. */
    public Optional<Entity> findAnyById(UUID appId, UUID entityId) {
        Objects.requireNonNull(appId, "appId");
        Objects.requireNonNull(entityId, "entityId");
        if (entityId.version() != 1) {
            return Optional.empty();
        }
        Row row = session.execute(selectEntityById.bind(appId, entityId)).one();
        return row == null ? Optional.empty() : Optional.of(mapEntity(row));
    }

    public Optional<Entity> findByIdOrName(UUID appId, String rawCollection, String idOrName) {
        Objects.requireNonNull(appId, "appId");
        String collection = CollectionNames.normalizeCollection(rawCollection);
        if (idOrName == null || idOrName.isBlank()) {
            return Optional.empty();
        }
        String trimmed = idOrName.trim();
        Optional<UUID> parsedUuid = tryParseUuid(trimmed);
        if (parsedUuid.isPresent()) {
            return findById(appId, collection, parsedUuid.get());
        }

        String normalizedValue = trimmed.toLowerCase(Locale.ROOT);
        for (String keyName : CollectionNames.uniqueKeysFor(collection)) {
            Row keyRow = session.execute(
                    selectUniqueKey.bind(appId, collection, keyName, normalizedValue)).one();
            if (keyRow != null) {
                UUID entityId = keyRow.getUuid("entity_id");
                if (entityId != null) {
                    Optional<Entity> found = findById(appId, collection, entityId);
                    if (found.isPresent()) {
                        return found;
                    }
                }
            }
        }
        return Optional.empty();
    }

    public Entity update(UUID appId, String rawCollection, String idOrName, ObjectNode patch) {
        Objects.requireNonNull(appId, "appId");
        Objects.requireNonNull(patch, "patch");
        String collection = CollectionNames.normalizeCollection(rawCollection);

        Entity existing = findByIdOrName(appId, collection, idOrName)
                .orElseThrow(() -> new NotFoundException("entity_not_found",
                        "Entity '" + idOrName + "' not found in collection '" + collection + "'"));

        ObjectNode merged = Entity.merge(existing.properties(), patch);
        Map<String, String> oldKeys = extractUniqueKeys(collection, existing.properties());
        Map<String, String> newKeys = extractUniqueKeys(collection, merged);

        Map<String, String> keysToClaim = new LinkedHashMap<>();
        for (Map.Entry<String, String> entry : newKeys.entrySet()) {
            String oldVal = oldKeys.get(entry.getKey());
            if (!entry.getValue().equals(oldVal)) {
                keysToClaim.put(entry.getKey(), entry.getValue());
            }
        }

        List<Map.Entry<String, String>> newlyClaimed =
                claimKeys(appId, collection, existing.uuid(), keysToClaim);

        long nextVersion = existing.version() + 1L;
        Instant now = Instant.now();
        String newUniqueName = firstValue(newKeys);
        String json = serializeJson(merged);

        try {
            session.execute(updateEntity.bind(
                    newUniqueName, nextVersion, json, now, appId, existing.uuid()));
        } catch (RuntimeException e) {
            releaseKeys(appId, collection, existing.uuid(), newlyClaimed);
            throw e;
        }

        List<Map.Entry<String, String>> keysToRelease = new ArrayList<>();
        for (Map.Entry<String, String> entry : oldKeys.entrySet()) {
            String newVal = newKeys.get(entry.getKey());
            if (!entry.getValue().equals(newVal)) {
                keysToRelease.add(entry);
            }
        }
        releaseKeys(appId, collection, existing.uuid(), keysToRelease);

        return new Entity(
                existing.uuid(),
                collection,
                existing.type(),
                newUniqueName,
                nextVersion,
                existing.created(),
                now,
                merged);
    }

    public Entity delete(UUID appId, String rawCollection, String idOrName) {
        Objects.requireNonNull(appId, "appId");
        String collection = CollectionNames.normalizeCollection(rawCollection);

        Entity existing = findByIdOrName(appId, collection, idOrName)
                .orElseThrow(() -> new NotFoundException("entity_not_found",
                        "Entity '" + idOrName + "' not found in collection '" + collection + "'"));

        Map<String, String> oldKeys = extractUniqueKeys(collection, existing.properties());
        releaseKeys(appId, collection, existing.uuid(), List.copyOf(oldKeys.entrySet()));

        session.execute(deleteMember.bind(
                appId, collection, bucketFor(existing.uuid()), existing.uuid()));
        session.execute(deleteEntityById.bind(appId, existing.uuid()));

        return existing;
    }

    public Page<Entity> listCollection(UUID appId, String rawCollection, int limit, String cursor) {
        Objects.requireNonNull(appId, "appId");
        String collection = CollectionNames.normalizeCollection(rawCollection);
        if (limit < 1 || limit > MAX_PAGE_SIZE) {
            throw new BadRequestException("invalid_limit",
                    "limit must be between 1 and " + MAX_PAGE_SIZE);
        }

        int bucket = 0;
        byte[] pagingState = null;
        if (cursor != null && !cursor.isBlank()) {
            CollectionCursor.Decoded decoded = CollectionCursor.decode(cursor);
            bucket = decoded.bucket();
            pagingState = decoded.pagingState();
        }

        List<UUID> ids = new ArrayList<>(limit);
        String nextCursor = null;

        while (ids.size() < limit && bucket < NUM_BUCKETS) {
            int remaining = limit - ids.size();
            BoundStatement stmt = selectBucketMembers.bind(appId, collection, bucket)
                    .setPageSize(remaining);
            if (pagingState != null && pagingState.length > 0) {
                stmt = stmt.setPagingState(ByteBuffer.wrap(pagingState));
            }

            ResultSet rs = session.execute(stmt);
            // Read only what is already in the current CQL page so the driver does not auto-fetch ahead.
            int avail = rs.getAvailableWithoutFetching();
            for (int i = 0; i < avail; i++) {
                Row row = rs.one();
                if (row != null) {
                    ids.add(row.getUuid("entity_id"));
                }
            }

            ByteBuffer nextState = rs.getExecutionInfo().getPagingState();
            if (nextState != null && nextState.hasRemaining()) {
                nextCursor = CollectionCursor.encode(bucket, toBytes(nextState));
                break;
            }
            bucket++;
            pagingState = null;
        }

        if (nextCursor == null && bucket < NUM_BUCKETS) {
            for (int b = bucket; b < NUM_BUCKETS; b++) {
                Row probe = session.execute(probeBucketMember.bind(appId, collection, b)).one();
                if (probe != null) {
                    nextCursor = CollectionCursor.encode(b, new byte[0]);
                    break;
                }
            }
        }

        List<Entity> hydrated = new ArrayList<>(ids.size());
        for (UUID id : ids) {
            findById(appId, collection, id).ifPresent(hydrated::add);
        }
        return new Page<>(hydrated, nextCursor);
    }

    private final Map<String, String> collectionAliases = new ConcurrentHashMap<>();

    /**
     * Resolves a collection path segment. Usergrid SDKs address an entity by its {@code type}, the
     * singular of its collection ({@code /dish/{uuid}} for the {@code dishes} collection), so a
     * name that is not a collection of the app but is the singular of one maps to that collection.
     * Anything else is returned normalized and unchanged.
     */
    public String resolveCollection(UUID appId, String rawCollection) {
        String collection = CollectionNames.normalizeCollection(rawCollection);
        String key = appId + ":" + collection;
        if (knownCollections.contains(key)) {
            return collection;
        }
        String cached = collectionAliases.get(key);
        if (cached != null) {
            return cached;
        }
        String resolved = collection;
        boolean exists = false;
        for (String known : listCollections(appId)) {
            knownCollections.add(appId + ":" + known);
            if (known.equals(collection)) {
                exists = true;
            } else if (!exists && CollectionNames.singularize(known).equals(collection)) {
                resolved = known;
            }
        }
        if (exists) {
            return collection;
        }
        if (!resolved.equals(collection)) {
            collectionAliases.put(key, resolved);
        }
        return resolved;
    }

    /** Returns every collection name registered for an application. */
    public List<String> listCollections(UUID appId) {
        Objects.requireNonNull(appId, "appId");
        List<String> collections = new ArrayList<>();
        for (Row row : session.execute(selectAppCollections.bind(appId))) {
            String col = row.getString("collection");
            if (col != null) {
                collections.add(col);
            }
        }
        return List.copyOf(collections);
    }

    /** Result of {@link #countMembers}: the count, and whether counting stopped at the cap. */
    public record MemberCount(long count, boolean capped) {
    }

    /**
     * Counts the entities in a collection across all hash buckets, stopping at {@code cap}.
     * If more than {@code cap} members exist, returns {@code cap} with {@code capped=true},
     * so the cost of the call is bounded.
     */
    public MemberCount countMembers(UUID appId, String rawCollection, int cap) {
        Objects.requireNonNull(appId, "appId");
        if (cap < 1) {
            throw new IllegalArgumentException("cap must be positive");
        }
        String collection = CollectionNames.normalizeCollection(rawCollection);
        long count = 0;
        for (int bucket = 0; bucket < NUM_BUCKETS; bucket++) {
            BoundStatement stmt = selectBucketMembers.bind(appId, collection, bucket)
                    .setPageSize(Math.min(cap + 1, MAX_PAGE_SIZE));
            for (Row ignored : session.execute(stmt)) {
                if (++count > cap) {
                    return new MemberCount(cap, true);
                }
            }
        }
        return new MemberCount(count, false);
    }

    /** Streams every entity ID in a collection across all 16 hash buckets. */
    public void streamCollectionIds(UUID appId, String rawCollection, Consumer<UUID> consumer) {
        Objects.requireNonNull(appId, "appId");
        Objects.requireNonNull(consumer, "consumer");
        String collection = CollectionNames.normalizeCollection(rawCollection);
        for (int bucket = 0; bucket < NUM_BUCKETS; bucket++) {
            for (Row row : session.execute(selectBucketMembers.bind(appId, collection, bucket))) {
                UUID id = row.getUuid("entity_id");
                if (id != null) {
                    consumer.accept(id);
                }
            }
        }
    }

    private List<Map.Entry<String, String>> claimKeys(
            UUID appId, String collection, UUID entityId, Map<String, String> keys) {
        List<Map.Entry<String, String>> claimed = new ArrayList<>(keys.size());
        for (Map.Entry<String, String> entry : keys.entrySet()) {
            ResultSet rs = session.execute(claimUniqueKey.bind(
                    appId, collection, entry.getKey(), entry.getValue(), entityId));
            if (!rs.wasApplied()) {
                releaseKeys(appId, collection, entityId, claimed);
                throw new ConflictException("entity_unique_property_exists",
                        "Entity with " + entry.getKey() + " '" + entry.getValue()
                                + "' already exists in collection '" + collection + "'");
            }
            claimed.add(entry);
        }
        return claimed;
    }

    private void releaseKeys(
            UUID appId, String collection, UUID entityId, List<Map.Entry<String, String>> keys) {
        for (Map.Entry<String, String> entry : keys) {
            try {
                session.execute(releaseUniqueKey.bind(
                        appId, collection, entry.getKey(), entry.getValue(), entityId));
            } catch (RuntimeException ignored) {
                // Best-effort cleanup during rollback or delete.
            }
        }
    }

    private static Map<String, String> extractUniqueKeys(String collection, ObjectNode properties) {
        Map<String, String> keys = new LinkedHashMap<>();
        for (String keyName : CollectionNames.uniqueKeysFor(collection)) {
            if (properties.hasNonNull(keyName)) {
                JsonNode node = properties.get(keyName);
                if (node.isValueNode()) {
                    String value = node.asText().trim().toLowerCase(Locale.ROOT);
                    if (!value.isEmpty()) {
                        keys.put(keyName, value);
                    }
                }
            }
        }
        return keys;
    }

    private static String firstValue(Map<String, String> map) {
        return map.isEmpty() ? null : map.values().iterator().next();
    }

    private Entity mapEntity(Row row) {
        String collection = row.getString("collection");
        return new Entity(
                row.getUuid("entity_id"),
                collection,
                CollectionNames.singularize(collection),
                row.getString("unique_name"),
                row.getLong("version"),
                row.getInstant("created_at"),
                row.getInstant("modified_at"),
                deserializeJson(row.getString("payload_json")));
    }

    private String serializeJson(ObjectNode properties) {
        try {
            return objectMapper.writeValueAsString(properties);
        } catch (JsonProcessingException e) {
            throw new UncheckedIOException("Failed to serialize entity properties", e);
        }
    }

    private ObjectNode deserializeJson(String json) {
        if (json == null || json.isBlank()) {
            return objectMapper.createObjectNode();
        }
        try {
            JsonNode parsed = objectMapper.readTree(json);
            if (parsed instanceof ObjectNode obj) {
                return obj;
            }
            return objectMapper.createObjectNode();
        } catch (JsonProcessingException e) {
            throw new UncheckedIOException("Failed to parse stored entity payload", e);
        }
    }

    private static Optional<UUID> tryParseUuid(String raw) {
        if (raw.length() != 36) {
            return Optional.empty();
        }
        try {
            return Optional.of(UUID.fromString(raw));
        } catch (IllegalArgumentException e) {
            return Optional.empty();
        }
    }

    private static byte[] toBytes(ByteBuffer buf) {
        ByteBuffer dup = buf.duplicate();
        byte[] bytes = new byte[dup.remaining()];
        dup.get(bytes);
        return bytes;
    }
}
