package org.losergrid.search.opensearch;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.ObjectMapper;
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
}
