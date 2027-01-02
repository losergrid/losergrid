package org.losergrid.storage.cql;

import com.datastax.oss.driver.api.core.CqlIdentifier;
import com.datastax.oss.driver.api.core.CqlSession;
import com.datastax.oss.driver.api.core.cql.SimpleStatement;
import java.util.List;

/**
 * Applies LoserGrid's CQL schema on startup.
 *
 * <p>Statements are idempotent ({@code IF NOT EXISTS}), so running the migrator
 * repeatedly is safe. A versioned migration ledger can be added once there is
 * more than one script.
 */
public final class SchemaMigrator {

    public static final List<String> SCRIPTS = List.of(
            "cql/V001__initial_schema.cql",
            "cql/V002__organizations.cql",
            "cql/V003__graph_edge_index.cql",
            "cql/V004__reindex_metadata.cql",
            "cql/V005__auth_and_rbac.cql",
            "cql/V006__activities.cql",
            "cql/V007__counters.cql",
            "cql/V008__session_versions.cql");

    private final CqlSession session;

    public SchemaMigrator(CqlSession session) {
        this.session = session;
    }

    /**
     * Creates the keyspace if needed, then applies every migration script to it.
     *
     * @param keyspace          keyspace name, e.g. {@code losergrid}
     * @param replicationClause CQL replication map, e.g.
     *                          {@code {'class': 'SimpleStrategy', 'replication_factor': 1}}
     */
    public void migrate(String keyspace, String replicationClause) {
        migrate(keyspace, replicationClause, true);
    }

    /**
     * Applies every migration script to the keyspace, optionally creating the keyspace first.
     *
     * @param keyspace          keyspace name, e.g. {@code losergrid}
     * @param replicationClause CQL replication map, e.g.
     *                          {@code {'class': 'SimpleStrategy', 'replication_factor': 1}}
     * @param createKeyspace    when {@code false}, skips {@code CREATE KEYSPACE IF NOT EXISTS}
     *                          so a role restricted to an existing keyspace can still run table
     *                          migrations
     */
    public void migrate(String keyspace, String replicationClause, boolean createKeyspace) {
        CqlIdentifier ks = CqlIdentifier.fromInternal(keyspace);
        if (createKeyspace) {
            session.execute("CREATE KEYSPACE IF NOT EXISTS " + ks.asCql(true)
                    + " WITH replication = " + replicationClause);
        }
        for (String script : SCRIPTS) {
            for (String cql : CqlScript.fromClasspath(script).statements()) {
                session.execute(SimpleStatement.newInstance(cql).setKeyspace(ks));
            }
        }
    }
}
