package org.losergrid.storage.cql;

import com.datastax.oss.driver.api.core.CqlIdentifier;
import com.datastax.oss.driver.api.core.CqlSession;
import com.datastax.oss.driver.api.core.cql.BatchStatement;
import com.datastax.oss.driver.api.core.cql.BatchStatementBuilder;
import com.datastax.oss.driver.api.core.cql.DefaultBatchType;
import com.datastax.oss.driver.api.core.cql.PreparedStatement;
import com.datastax.oss.driver.api.core.cql.Row;
import com.datastax.oss.driver.api.core.cql.SimpleStatement;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.SortedMap;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.losergrid.core.exception.BadRequestException;

/**
 * Application counters in Cassandra counter tables, bucketed by {@link CounterResolution}.
 *
 * <p>One increment updates every resolution in a single counter batch, so the buckets stay
 * in step. Counter names are also written to {@code app_counter_names} so they can be listed.
 */
public final class CounterRepository {

    /** Most buckets one {@link #read} call returns. Wider requests are rejected. */
    public static final int MAX_BUCKETS = 1000;

    private final CqlSession session;

    private final PreparedStatement incrementCounter;
    private final PreparedStatement selectBuckets;
    private final PreparedStatement insertName;
    private final PreparedStatement selectNames;

    private final Set<String> knownNames = ConcurrentHashMap.newKeySet();

    public CounterRepository(CqlSession session, String keyspace) {
        this.session = Objects.requireNonNull(session, "session");
        CqlIdentifier ks = CqlIdentifier.fromInternal(Objects.requireNonNull(keyspace, "keyspace"));

        this.incrementCounter = session.prepare(SimpleStatement.newInstance(
                "UPDATE app_counters SET value = value + ? "
                        + "WHERE app_id = ? AND name = ? AND resolution = ? AND bucket = ?")
                .setKeyspace(ks));
        this.selectBuckets = session.prepare(SimpleStatement.newInstance(
                "SELECT bucket, value FROM app_counters "
                        + "WHERE app_id = ? AND name = ? AND resolution = ? AND bucket >= ? AND bucket <= ? "
                        + "LIMIT ?")
                .setKeyspace(ks));
        this.insertName = session.prepare(SimpleStatement.newInstance(
                "INSERT INTO app_counter_names (app_id, name) VALUES (?, ?)")
                .setKeyspace(ks));
        this.selectNames = session.prepare(SimpleStatement.newInstance(
                "SELECT name FROM app_counter_names WHERE app_id = ?")
                .setKeyspace(ks));
    }

    /**
     * Adds {@code delta} to counter {@code name} in the bucket of every resolution that contains
     * {@code timestampMillis}.
     */
    public void increment(UUID appId, String name, long delta, long timestampMillis) {
        Objects.requireNonNull(appId, "appId");
        Objects.requireNonNull(name, "name");

        BatchStatementBuilder batch = BatchStatement.builder(DefaultBatchType.COUNTER);
        for (CounterResolution resolution : CounterResolution.values()) {
            batch.addStatement(incrementCounter.bind(
                    delta, appId, name, resolution.cqlValue(), resolution.bucketStart(timestampMillis)));
        }
        session.execute(batch.build());

        if (knownNames.add(appId + ":" + name)) {
            session.execute(insertName.bind(appId, name));
        }
    }

    /** Counter names used by the application, in name order. */
    public List<String> listNames(UUID appId) {
        Objects.requireNonNull(appId, "appId");
        List<String> names = new ArrayList<>();
        for (Row row : session.execute(selectNames.bind(appId))) {
            names.add(row.getString("name"));
        }
        names.sort(null);
        return names;
    }

    /**
     * Values of counter {@code name} for buckets that overlap {@code [startMillis, endMillis]},
     * keyed by bucket start in epoch millis. Buckets with no increments are absent.
     *
     * @throws BadRequestException when the range holds more than {@link #MAX_BUCKETS} buckets
     */
    public SortedMap<Long, Long> read(UUID appId, String name, CounterResolution resolution,
                                      long startMillis, long endMillis) {
        Objects.requireNonNull(appId, "appId");
        Objects.requireNonNull(name, "name");
        Objects.requireNonNull(resolution, "resolution");
        if (startMillis > endMillis) {
            throw new BadRequestException("invalid_request", "start_time must not be after end_time");
        }
        long from = resolution.bucketStart(startMillis);
        long to = resolution.bucketStart(endMillis);

        List<Row> rows = session.execute(selectBuckets.bind(
                appId, name, resolution.cqlValue(), from, to, MAX_BUCKETS + 1)).all();
        if (rows.size() > MAX_BUCKETS) {
            throw new BadRequestException("counter_range_too_large",
                    "The range holds more than " + MAX_BUCKETS + " buckets; narrow start_time and end_time"
                            + " or use a coarser resolution");
        }
        SortedMap<Long, Long> values = new TreeMap<>();
        for (Row row : rows) {
            values.put(row.getLong("bucket"), row.getLong("value"));
        }
        return values;
    }
}
