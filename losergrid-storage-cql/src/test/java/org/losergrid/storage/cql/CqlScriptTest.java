package org.losergrid.storage.cql;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;

class CqlScriptTest {

    @Test
    void initialSchemaDefinesAllTables() {
        List<String> statements = CqlScript.fromClasspath("cql/V001__initial_schema.cql").statements();

        assertThat(statements)
                .allSatisfy(s -> assertThat(s).startsWith("CREATE TABLE IF NOT EXISTS"))
                .extracting(s -> s.split(" ")[5])
                .containsExactly(
                        "entities_by_id",
                        "entities_by_unique_key",
                        "collection_members",
                        "graph_edges_out",
                        "graph_edges_in",
                        "tenants");
    }

    @Test
    void organizationsMigrationDefinesOrganizationsTable() {
        List<String> statements = CqlScript.fromClasspath("cql/V002__organizations.cql").statements();

        assertThat(statements)
                .allSatisfy(s -> assertThat(s).startsWith("CREATE TABLE IF NOT EXISTS"))
                .extracting(s -> s.split(" ")[5])
                .containsExactly("organizations");
    }

    @Test
    void graphEdgeIndexMigrationDefinesLookupAndEdgeTypeTables() {
        List<String> statements = CqlScript.fromClasspath("cql/V003__graph_edge_index.cql").statements();

        assertThat(statements)
                .allSatisfy(s -> assertThat(s).startsWith("CREATE TABLE IF NOT EXISTS"))
                .extracting(s -> s.split(" ")[5])
                .containsExactly("graph_edges_lookup", "entity_edge_types");
    }

    @Test
    void reindexMetadataMigrationDefinesAppsByIdAndCollectionsTables() {
        List<String> statements = CqlScript.fromClasspath("cql/V004__reindex_metadata.cql").statements();

        assertThat(statements)
                .allSatisfy(s -> assertThat(s).startsWith("CREATE TABLE IF NOT EXISTS"))
                .extracting(s -> s.split(" ")[5])
                .containsExactly("apps_by_id", "app_collections");
    }

    @Test
    void authAndRbacMigrationDefinesCredentialTokenAndRbacTables() {
        List<String> statements = CqlScript.fromClasspath("cql/V005__auth_and_rbac.cql").statements();

        assertThat(statements)
                .allSatisfy(s -> assertThat(s).startsWith("CREATE TABLE IF NOT EXISTS"))
                .extracting(s -> s.split(" ")[5])
                .containsExactly(
                        "admin_users",
                        "org_admins",
                        "admin_orgs",
                        "client_credentials",
                        "client_credentials_by_owner",
                        "user_credentials",
                        "refresh_tokens",
                        "revoked_tokens",
                        "app_rbac",
                        "role_permissions",
                        "user_permissions",
                        "user_roles",
                        "role_users",
                        "group_roles",
                        "role_groups",
                        "group_users",
                        "user_groups");
    }

    @Test
    void sessionVersionMigrationIsIdempotent() {
        List<String> statements = CqlScript.fromClasspath("cql/V008__session_versions.cql").statements();

        assertThat(statements).hasSize(2);
        assertThat(statements.get(0)).startsWith("CREATE TABLE IF NOT EXISTS session_versions");
        assertThat(statements.get(1)).isEqualTo("ALTER TABLE refresh_tokens ADD IF NOT EXISTS session_version bigint");
    }

    @Test
    void schemaMigratorRunsEveryScriptInOrder() {
        assertThat(SchemaMigrator.SCRIPTS).last().isEqualTo("cql/V008__session_versions.cql");
        assertThat(SchemaMigrator.SCRIPTS).isSorted();
    }

    @Test
    void stripsCommentsAndBlankStatements() {
        CqlScript script = CqlScript.parse("test", """
                -- header comment
                CREATE TABLE a (id int PRIMARY KEY); -- trailing
                ;
                CREATE TABLE b (
                  id int PRIMARY KEY
                );
                """);

        assertThat(script.statements()).containsExactly(
                "CREATE TABLE a (id int PRIMARY KEY)",
                "CREATE TABLE b ( id int PRIMARY KEY )");
    }
}
