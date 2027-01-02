package org.losergrid.storage.cql;

import static org.assertj.core.api.Assertions.assertThat;

import com.datastax.oss.driver.api.core.CqlSession;
import com.datastax.oss.driver.api.core.cql.SimpleStatement;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class SchemaMigratorTest {

    private static int expectedTableStatements() {
        int total = 0;
        for (String script : SchemaMigrator.SCRIPTS) {
            total += CqlScript.fromClasspath(script).statements().size();
        }
        return total;
    }

    private static CqlSession recordingSession(List<String> executed) {
        return (CqlSession) Proxy.newProxyInstance(
                CqlSession.class.getClassLoader(),
                new Class<?>[] {CqlSession.class},
                (proxy, method, args) -> {
                    if (method.getName().equals("execute") && args != null && args.length == 1) {
                        if (args[0] instanceof String cql) {
                            executed.add(cql);
                        } else if (args[0] instanceof SimpleStatement stmt) {
                            executed.add(stmt.getQuery());
                        }
                        return null;
                    }
                    throw new UnsupportedOperationException("Unexpected call: " + method.getName());
                });
    }

    @Test
    void twoArgMigrateCreatesKeyspaceAndRunsAllScripts() {
        List<String> executed = new ArrayList<>();
        new SchemaMigrator(recordingSession(executed))
                .migrate("my_ks", "{'class': 'SimpleStrategy', 'replication_factor': 1}");

        assertThat(executed).hasSize(1 + expectedTableStatements());
        assertThat(executed.getFirst())
                .startsWith("CREATE KEYSPACE IF NOT EXISTS my_ks WITH replication = ");
    }

    @Test
    void migrateWithCreateKeyspaceTrueCreatesKeyspaceAndRunsAllScripts() {
        List<String> executed = new ArrayList<>();
        new SchemaMigrator(recordingSession(executed))
                .migrate("my_ks", "{'class': 'SimpleStrategy', 'replication_factor': 1}", true);

        assertThat(executed).hasSize(1 + expectedTableStatements());
        assertThat(executed.getFirst()).startsWith("CREATE KEYSPACE IF NOT EXISTS my_ks");
    }

    @Test
    void migrateWithCreateKeyspaceFalseSkipsKeyspaceCreationAndRunsAllScripts() {
        List<String> executed = new ArrayList<>();
        new SchemaMigrator(recordingSession(executed))
                .migrate("my_ks", "{'class': 'SimpleStrategy', 'replication_factor': 1}", false);

        assertThat(executed).hasSize(expectedTableStatements());
        assertThat(executed).noneMatch(s -> s.toUpperCase().contains("CREATE KEYSPACE"));
    }
}
