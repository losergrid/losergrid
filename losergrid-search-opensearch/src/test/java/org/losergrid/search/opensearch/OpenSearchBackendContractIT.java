package org.losergrid.search.opensearch;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.losergrid.core.exception.BadRequestException;
import org.losergrid.ql.QlParser;
import org.losergrid.ql.QueryScope;
import org.losergrid.search.IndexBatchResult;
import org.losergrid.search.IndexDocument;
import org.losergrid.search.SearchBackend;
import org.losergrid.search.contract.AbstractSearchBackendContractIT;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@Testcontainers
class OpenSearchBackendContractIT extends AbstractSearchBackendContractIT {

    private static final String INDEX = "losergrid";

    @Container
    static final GenericContainer<?> opensearchContainer = new GenericContainer<>("opensearchproject/opensearch:2.19.1")
            .withEnv("discovery.type", "single-node")
            .withEnv("DISABLE_SECURITY_PLUGIN", "true")
            .withEnv("OPENSEARCH_JAVA_OPTS", "-Xms512m -Xmx512m")
            .withExposedPorts(9200)
            .waitingFor(Wait.forHttp("/_cluster/health").forPort(9200).forStatusCode(200))
            .withStartupTimeout(Duration.ofMinutes(3));

    private static OpenSearchSearchBackend backend;

    @BeforeAll
    static void setUpBackend() {
        String url = "http://" + opensearchContainer.getHost() + ":" + opensearchContainer.getMappedPort(9200);
        backend = OpenSearchSearchBackend.connect(
                url, INDEX, null, null, Duration.ofMinutes(5), new ObjectMapper());
    }

    @AfterAll
    static void tearDownBackend() {
        if (backend != null) {
            backend.close();
        }
    }

    @Override
    protected SearchBackend backend() {
        return backend;
    }

    @Test
    void rejectsMalformedCursorWithBadRequest() {
        QueryScope scope = QueryScope.collection(UUID.randomUUID(), "items");
        assertThatThrownBy(() -> backend.queryEngine().execute(
                QlParser.parseAst(""), scope, 10, "not-a-valid-cursor"))
                .isInstanceOf(BadRequestException.class)
                .hasMessageContaining("cursor");
    }

    @Test
    void rejectsUnknownAndExpiredPitCursorWithInvalidCursor() throws Exception {
        QueryScope scope = QueryScope.collection(UUID.randomUUID(), "items");
        String fakeCursor = Base64.getUrlEncoder().withoutPadding()
                .encodeToString("{\"p\":\"expired-pit-id\",\"s\":[1,\"a\"]}".getBytes(StandardCharsets.UTF_8));
        assertThatThrownBy(() -> backend.queryEngine().execute(
                QlParser.parseAst(""), scope, 10, fakeCursor))
                .isInstanceOf(BadRequestException.class)
                .satisfies(ex -> assertThat(((BadRequestException) ex).errorCode())
                        .as("response: %s", ex.getMessage())
                        .isEqualTo("invalid_cursor"));

        // Also verify a real PIT that has been closed/expired returns invalid_cursor.
        UUID appId = UUID.randomUUID();
        QueryScope pagedScope = QueryScope.collection(appId, "items");
        IndexDocument d1 = doc(appId, "items", "item", UUID.randomUUID(), 1L, MAPPER.createObjectNode().put("n", 1));
        IndexDocument d2 = doc(appId, "items", "item", UUID.randomUUID(), 1L, MAPPER.createObjectNode().put("n", 2));
        backend.indexer().upsertBatch(List.of(d1, d2), true);

        String realCursor = backend.queryEngine().execute(QlParser.parseAst("n >= 1 order by n asc"), pagedScope, 1, null)
                .nextCursor();
        assertThat(realCursor).isNotNull();

        String pitId = MAPPER.readTree(Base64.getUrlDecoder().decode(realCursor)).path("p").asText();
        String url = "http://" + opensearchContainer.getHost() + ":" + opensearchContainer.getMappedPort(9200);
        try (OpenSearchHttpClient client = new OpenSearchHttpClient(url, null, null, MAPPER)) {
            var body = MAPPER.createObjectNode();
            body.putArray("pit_id").add(pitId);
            assertThat(client.deleteJson("/_search/point_in_time", body).is2xx()).isTrue();
        }

        assertThatThrownBy(() -> backend.queryEngine().execute(
                QlParser.parseAst("n >= 1 order by n asc"), pagedScope, 1, realCursor))
                .isInstanceOf(BadRequestException.class)
                .satisfies(ex -> assertThat(((BadRequestException) ex).errorCode())
                        .as("response: %s", ex.getMessage())
                        .isEqualTo("invalid_cursor"));
    }

    @Test
    void acceptsSubsequentUpdateAfterFullAppReindex() {
        UUID appId = UUID.randomUUID();
        UUID entityId = UUID.randomUUID();
        QueryScope scope = QueryScope.collection(appId, "books");

        IndexDocument v1 = doc(appId, "books", "book", entityId, 1L,
                MAPPER.createObjectNode().put("title", "Dune"));
        assertThat(backend.indexer().upsertBatch(List.of(v1), true).upserted()).isEqualTo(1);

        backend.indexer().deleteApp(appId);
        backend.indexer().commit();
        assertThat(backend.indexer().upsertReindexBatch(List.of(v1))).isEqualTo(1);
        backend.indexer().commit();

        // A stale pre-reindex write must still be rejected.
        IndexDocument staleV0 = doc(appId, "books", "book", entityId, 0L,
                MAPPER.createObjectNode().put("title", "Old Draft"));
        IndexBatchResult stale = backend.indexer().upsertBatch(List.of(staleV0), true);
        assertThat(stale.upserted()).isZero();
        assertThat(stale.skippedStale()).isEqualTo(1);

        // The next Cassandra version (v2) must succeed after deleteApp + upsertReindexBatch.
        IndexDocument v2 = doc(appId, "books", "book", entityId, 2L,
                MAPPER.createObjectNode().put("title", "Dune Messiah"));
        IndexBatchResult updated = backend.indexer().upsertBatch(List.of(v2), true);
        assertThat(updated.upserted()).isEqualTo(1);
        assertThat(updated.skippedStale()).isZero();
        assertThat(queryIds("title = 'dune messiah'", scope)).containsExactly(entityId);
    }

    @Test
    void deleteAppRemovesUnrefreshedPendingWrites() {
        UUID appA = UUID.randomUUID();
        UUID appB = UUID.randomUUID();
        QueryScope scopeA = QueryScope.collection(appA, "items");
        QueryScope scopeB = QueryScope.collection(appB, "items");

        IndexDocument seedA = doc(appA, "items", "item", UUID.randomUUID(), 1L,
                MAPPER.createObjectNode().put("title", "seeded"));
        IndexDocument docB = doc(appB, "items", "item", UUID.randomUUID(), 1L,
                MAPPER.createObjectNode().put("title", "untouched"));
        backend.indexer().upsertBatch(List.of(seedA, docB), true);

        // Disable automatic refresh on appA's index to make the pre-refresh window deterministic.
        String url = "http://" + opensearchContainer.getHost() + ":" + opensearchContainer.getMappedPort(9200);
        String appAIndex = OpenSearchDocumentIds.indexName(INDEX, appA);
        try (OpenSearchHttpClient client = new OpenSearchHttpClient(url, null, null, MAPPER)) {
            var settings = MAPPER.createObjectNode();
            settings.putObject("index").put("refresh_interval", "-1");
            assertThat(client.putJson("/" + appAIndex + "/_settings", settings).is2xx()).isTrue();
        }

        IndexDocument pendingA = doc(appA, "items", "item", UUID.randomUUID(), 1L,
                MAPPER.createObjectNode().put("title", "pending"));
        assertThat(backend.indexer().upsertBatch(List.of(pendingA), false).upserted()).isEqualTo(1);

        backend.indexer().deleteApp(appA);
        backend.indexer().commit();

        assertThat(queryIds("", scopeA)).isEmpty();
        assertThat(queryIds("title = 'untouched'", scopeB)).containsExactly(docB.entityId());
    }

    @Test
    void bulkWriteThatRecreatesDeletedIndexKeepsLosergridMappings() {
        UUID appId = UUID.randomUUID();
        QueryScope scope = QueryScope.collection(appId, "places");
        IndexDocument place = doc(appId, "places", "place", UUID.randomUUID(), 1L,
                locatedAt("Raleigh Times", 35.7776, -78.6390));
        backend.indexer().upsertBatch(List.of(place), true);

        // Drop the index behind the indexer's back, as deleteApp on another API node would. The
        // indexer still has the app cached, so OpenSearch itself recreates the index.
        String url = "http://" + opensearchContainer.getHost() + ":" + opensearchContainer.getMappedPort(9200);
        try (OpenSearchHttpClient client = new OpenSearchHttpClient(url, null, null, MAPPER)) {
            assertThat(client.deleteJson("/" + OpenSearchDocumentIds.indexName(INDEX, appId), null).is2xx()).isTrue();
        }
        assertThat(backend.indexer().upsertReindexBatch(List.of(place))).isEqualTo(1);
        backend.indexer().commit();

        assertThat(queryIds("name = 'raleigh times' order by name asc", scope)).containsExactly(place.entityId());
        assertThat(queryIds("location within 5000 of 35.78, -78.64", scope)).containsExactly(place.entityId());
    }

    @Test
    void raisedFieldLimitAppliesToExistingAppIndexAfterRestart() {
        UUID appId = UUID.randomUUID();
        for (int batch = 0; batch < 4; batch++) {
            backend.indexer().upsertBatch(List.of(wideNumericDoc(appId, batch, 200)), true);
        }
        IndexDocument fifth = wideNumericDoc(appId, 4, 200);
        assertThatThrownBy(() -> backend.indexer().upsertBatch(List.of(fifth), true))
                .hasMessageContaining("Limit of total fields");

        // A new backend instance with the same prefix and a higher limit stands in for a restart.
        String url = "http://" + opensearchContainer.getHost() + ":" + opensearchContainer.getMappedPort(9200);
        try (OpenSearchSearchBackend restarted = OpenSearchSearchBackend.connect(
                url, INDEX, null, null, Duration.ofMinutes(5), 2000, MAPPER)) {
            assertThat(restarted.indexer().upsertBatch(List.of(fifth), true).upserted()).isEqualTo(1);
        } finally {
            // The index template is shared by prefix: restore the default limit for the other tests.
            OpenSearchSearchBackend.connect(url, INDEX).close();
        }
    }

    @Test
    void geoQueryOnAbsentFieldReturnsEmptyResult() {
        // Existing app index without any geo_point field mapped yet
        UUID existingApp = UUID.randomUUID();
        QueryScope existingScope = QueryScope.collection(existingApp, "places");
        IndexDocument noGeo = doc(existingApp, "places", "place", UUID.randomUUID(), 1L,
                MAPPER.createObjectNode().put("name", "No Coordinates Yet"));
        backend.indexer().upsertBatch(List.of(noGeo), true);
        assertThat(queryIds("location within 5000 of 35.78, -78.64", existingScope)).isEmpty();

        // Brand-new app with no index created yet
        UUID freshApp = UUID.randomUUID();
        assertThat(queryIds("location within 5000 of 35.78, -78.64",
                QueryScope.collection(freshApp, "places"))).isEmpty();
    }

    @Test
    void mappingLimitExhaustionIsIsolatedPerAppAndConfigurable() {
        UUID appA = UUID.randomUUID();
        UUID appB = UUID.randomUUID();

        // Exhaust appA's default 1,000-field mapping cap using 5 docs x 200 distinct numeric fields.
        for (int batch = 0; batch < 4; batch++) {
            assertThat(backend.indexer().upsertBatch(
                    List.of(wideNumericDoc(appA, batch, 200)), true).upserted()).isEqualTo(1);
        }
        assertThatThrownBy(() -> backend.indexer().upsertBatch(
                List.of(wideNumericDoc(appA, 4, 200)), true))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("Limit of total fields");

        // Another tenant (appB) must still be able to create new dynamic fields and query cleanly.
        IndexDocument docB = doc(appB, "items", "item", UUID.randomUUID(), 1L,
                MAPPER.createObjectNode().put("brandNewField", "isolated"));
        assertThat(backend.indexer().upsertBatch(List.of(docB), true).upserted()).isEqualTo(1);
        assertThat(queryIds("brandNewField = 'isolated'", QueryScope.collection(appB, "items")))
                .containsExactly(docB.entityId());

        // Explicit maxFieldsPerApp configuration raises the per-app mapping capacity.
        String url = "http://" + opensearchContainer.getHost() + ":" + opensearchContainer.getMappedPort(9200);
        try (OpenSearchSearchBackend wideBackend = OpenSearchSearchBackend.connect(
                url, "losergrid-wide", null, null, Duration.ofMinutes(5), 2000, MAPPER)) {
            UUID appC = UUID.randomUUID();
            IndexDocument fifth = null;
            for (int batch = 0; batch < 5; batch++) {
                fifth = wideNumericDoc(appC, batch, 200);
                assertThat(wideBackend.indexer().upsertBatch(List.of(fifth), true).upserted()).isEqualTo(1);
            }
            var hits = wideBackend.queryEngine().execute(
                    QlParser.parseAst("f_4_199 = 199"), QueryScope.collection(appC, "wide"), 10, null).hits();
            assertThat(hits).extracting(ref -> ref.entityId()).containsExactly(fifth.entityId());
        }
    }

    private static ObjectNode locatedAt(String name, double latitude, double longitude) {
        ObjectNode props = MAPPER.createObjectNode().put("name", name);
        props.putObject("location").put("latitude", latitude).put("longitude", longitude);
        return props;
    }

    private static IndexDocument wideNumericDoc(UUID appId, int batch, int fieldCount) {
        var props = MAPPER.createObjectNode();
        for (int i = 0; i < fieldCount; i++) {
            props.put("f_" + batch + "_" + i, i);
        }
        return doc(appId, "wide", "wide", UUID.randomUUID(), 1L, props);
    }
}
