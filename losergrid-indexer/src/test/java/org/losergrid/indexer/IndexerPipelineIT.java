package org.losergrid.indexer;

import static org.assertj.core.api.Assertions.assertThat;

import com.datastax.oss.driver.api.core.CqlSession;
import com.datastax.oss.driver.api.core.config.DefaultDriverOption;
import com.datastax.oss.driver.api.core.config.DriverConfigLoader;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.nats.client.Connection;
import io.nats.client.JetStreamSubscription;
import io.nats.client.Message;
import io.nats.client.Nats;
import io.nats.client.PullSubscribeOptions;
import io.nats.client.api.ConsumerConfiguration;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.apache.solr.client.solrj.SolrClient;
import org.apache.solr.client.solrj.SolrQuery;
import org.apache.solr.client.solrj.SolrRequest;
import org.apache.solr.client.solrj.SolrServerException;
import org.apache.solr.client.solrj.impl.HttpJdkSolrClient;
import org.apache.solr.client.solrj.request.CollectionAdminRequest;
import org.apache.solr.client.solrj.response.QueryResponse;
import org.apache.solr.common.SolrDocument;
import org.apache.solr.common.SolrInputDocument;
import org.apache.solr.common.util.NamedList;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.losergrid.core.event.EntityEvent;
import org.losergrid.core.index.JsonFlattener;
import org.losergrid.core.model.Application;
import org.losergrid.core.model.Entity;
import org.losergrid.search.IndexBatchResult;
import org.losergrid.search.IndexDocument;
import org.losergrid.search.ReindexResult;
import org.losergrid.search.solr.SolrDocumentIds;
import org.losergrid.search.solr.SolrSearchBackend;
import org.losergrid.storage.cql.EntityRepository;
import org.losergrid.storage.cql.GraphRepository;
import org.losergrid.storage.cql.SchemaMigrator;
import org.losergrid.storage.cql.TenantRepository;
import org.testcontainers.cassandra.CassandraContainer;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.solr.SolrContainer;
import org.testcontainers.utility.MountableFile;

@Testcontainers
class IndexerPipelineIT {

    private static final String KEYSPACE = "losergrid_indexer_it";
    private static final String SOLR_COLLECTION = "losergrid";
    private static final ObjectMapper MAPPER = new ObjectMapper();

    @Container
    static final CassandraContainer cassandra = new CassandraContainer("cassandra:5.0")
            .withEnv("MAX_HEAP_SIZE", "512M")
            .withEnv("HEAP_NEWSIZE", "128M")
            .withStartupTimeout(Duration.ofMinutes(3));

    @Container
    static final SolrContainer solrContainer = new SolrContainer("solr:9")
            .withCopyFileToContainer(
                    MountableFile.forHostPath(resolveSolrConfigDir()),
                    "/opt/losergrid-solr/conf")
            .withStartupTimeout(Duration.ofMinutes(3));

    @Container
    static final GenericContainer<?> natsContainer = new GenericContainer<>("nats:2-alpine")
            .withCommand("-js", "-m", "8222")
            .withExposedPorts(4222, 8222)
            .waitingFor(Wait.forHttp("/varz").forPort(8222))
            .withStartupTimeout(Duration.ofMinutes(2));

    private static CqlSession session;
    private static TenantRepository tenants;
    private static EntityRepository entities;
    private static GraphRepository graph;
    private static SolrClient solrClient;
    private static SolrSearchBackend searchBackend;
    private static Connection nats;
    private static NatsEventPublisher publisher;
    private static EntityIndexingService indexer;
    private static IndexerWorker worker;

    @BeforeAll
    static void setUp() throws Exception {
        DriverConfigLoader loader = DriverConfigLoader.programmaticBuilder()
                .withDuration(DefaultDriverOption.REQUEST_TIMEOUT, Duration.ofSeconds(10))
                .withDuration(DefaultDriverOption.CONNECTION_INIT_QUERY_TIMEOUT, Duration.ofSeconds(10))
                .withDuration(DefaultDriverOption.METADATA_SCHEMA_REQUEST_TIMEOUT, Duration.ofSeconds(10))
                .build();
        session = CqlSession.builder()
                .withConfigLoader(loader)
                .addContactPoint(cassandra.getContactPoint())
                .withLocalDatacenter(cassandra.getLocalDatacenter())
                .build();
        new SchemaMigrator(session).migrate(
                KEYSPACE, "{'class': 'SimpleStrategy', 'replication_factor': 1}");

        tenants = new TenantRepository(session, KEYSPACE);
        entities = new EntityRepository(session, KEYSPACE, MAPPER);
        graph = new GraphRepository(session, KEYSPACE, entities);

        var upconfig = solrContainer.execInContainer(
                "solr", "zk", "upconfig",
                "-n", SOLR_COLLECTION,
                "-d", "/opt/losergrid-solr/conf",
                "-z", "localhost:9983");
        if (upconfig.getExitCode() != 0) {
            throw new IllegalStateException("solr zk upconfig failed: " + upconfig.getStderr());
        }

        String solrUrl = "http://" + solrContainer.getHost() + ":" + solrContainer.getSolrPort() + "/solr";
        solrClient = new HttpJdkSolrClient.Builder(solrUrl)
                .withConnectionTimeout(10, TimeUnit.SECONDS)
                .withRequestTimeout(30, TimeUnit.SECONDS)
                .build();

        CollectionAdminRequest.createCollection(SOLR_COLLECTION, SOLR_COLLECTION, 1, 1)
                .setRouterName("compositeId")
                .process(solrClient);

        String natsUrl = "nats://" + natsContainer.getHost() + ":" + natsContainer.getMappedPort(4222);
        nats = Nats.connect(natsUrl);
        NatsStreams.ensureStreams(nats.jetStreamManagement());
        publisher = new NatsEventPublisher(nats.jetStream(), MAPPER);
        searchBackend = new SolrSearchBackend(solrClient, SOLR_COLLECTION);
        indexer = new EntityIndexingService(searchBackend.indexer(), entities, graph, new JsonFlattener());
        worker = new IndexerWorker(nats, indexer, MAPPER);
        worker.start();
    }

    @AfterAll
    static void tearDown() throws Exception {
        if (worker != null) {
            worker.close();
        }
        if (nats != null) {
            nats.close();
        }
        if (solrClient != null) {
            solrClient.close();
        }
        if (session != null) {
            session.close();
        }
    }

    private static IndexDocument item(UUID appId, UUID id, long version) {
        Instant now = Instant.now();
        return new IndexDocument(appId, "items", id, "item", version, now, now, Map.of(), List.of(), List.of());
    }

    private static List<Object> visibleVersions(IndexDocument doc) throws Exception {
        SolrQuery query = new SolrQuery("id:\"" + SolrDocumentIds.of(doc.id()) + "\"").setFields("version_l");
        return solrClient.query(SOLR_COLLECTION, query).getResults().stream()
                .map(hit -> hit.getFieldValue("version_l")).toList();
    }

    @Test
    void rejectsStaleWriteBeforeCommitAndWaitsForSearchVisibility() throws Exception {
        var writer = searchBackend.indexer();
        IndexDocument newer = item(UUID.randomUUID(), UUID.randomUUID(), 2);
        IndexDocument older = item(newer.appId(), newer.entityId(), 1);
        writer.upsertBatch(List.of(newer), false);
        assertThat(writer.upsertBatch(List.of(older), false)).isEqualTo(new IndexBatchResult(0, 0, 1));
        writer.commit();
        assertThat(visibleVersions(newer)).containsExactly(2L);

        IndexDocument latest = item(newer.appId(), newer.entityId(), 3);
        writer.upsertBatch(List.of(latest), true);
        assertThat(visibleVersions(latest)).containsExactly(3L);
        writer.deleteBatch(List.of(latest.id()), true);
        assertThat(visibleVersions(latest)).isEmpty();
    }

    @Test
    void retriesPartialBatchWhenAnotherWriterWinsAfterLookup() throws Exception {
        UUID app = UUID.randomUUID();
        IndexDocument first = item(app, UUID.randomUUID(), 1);
        IndexDocument older = item(app, UUID.randomUUID(), 1);
        IndexDocument newer = item(app, older.entityId(), 2);
        // Insert a competing write after the first lookup and before the batch reaches Solr.
        SolrClient racingClient = new SolrClient() {
            private boolean injected;

            @Override
            public NamedList<Object> request(SolrRequest<?> request, String collection)
                    throws SolrServerException, IOException {
                var response = solrClient.request(request, collection);
                if (!injected) {
                    injected = true;
                    searchBackend.indexer().upsertBatch(List.of(newer), false);
                }
                return response;
            }

            @Override
            public void close() {
                // The fixture owns the delegate.
            }
        };
        var writer = new SolrSearchBackend(racingClient, SOLR_COLLECTION).indexer();
        assertThat(writer.upsertBatch(List.of(first, older), true)).isEqualTo(new IndexBatchResult(1, 0, 1));
        assertThat(visibleVersions(first)).containsExactly(1L);
        assertThat(visibleVersions(newer)).containsExactly(2L);
    }

    @Test
    void versionGuardHandlesLargeBatches() throws Exception {
        // The encoded version lookup for 200 composite IDs exceeds Solr's request-line limit.
        UUID appId = UUID.randomUUID();
        Instant now = Instant.now();
        List<IndexDocument> batch = new ArrayList<>();
        for (int i = 0; i < 200; i++) {
            batch.add(new IndexDocument(
                    appId, "items", UUID.randomUUID(), "item", 1L, now, now, Map.of(), List.of(), List.of()));
        }

        IndexDocument last = batch.getLast();
        SolrInputDocument newer = new SolrInputDocument();
        newer.setField("id", SolrDocumentIds.of(appId, last.entityId()));
        newer.setField("version_l", 2L);
        solrClient.add(SOLR_COLLECTION, newer);
        solrClient.commit(SOLR_COLLECTION);

        IndexBatchResult result = searchBackend.indexer().upsertBatch(batch, true);
        assertThat(result.upserted()).isEqualTo(199);
        assertThat(result.skippedStale()).isEqualTo(1);
    }

    @Test
    void asyncIndexingVersionGuardDlqAndFullReindex() throws Exception {
        Application app = tenants.createApplication(
                tenants.createOrganization("idxorg").name(),
                "idxapp");

        ObjectNode thaiProps = MAPPER.createObjectNode();
        thaiProps.put("name", "Thai Villa");
        thaiProps.put("cuisine", "thai");
        thaiProps.put("rating", 4.8);
        thaiProps.put("open", true);
        thaiProps.put("openedAt", "2026-01-15T12:00:00Z");
        thaiProps.putArray("tags").add("thai").add("curry");
        thaiProps.putObject("address").put("city", "Raleigh");
        thaiProps.putObject("location").put("latitude", 35.7796).put("longitude", -78.6382);

        Entity thai = entities.create(app.id(), "restaurants", thaiProps);
        Entity dave = entities.create(app.id(), "users",
                MAPPER.createObjectNode().put("username", "dave").put("email", "dave@idx.dev"));
        graph.connect(app.id(), dave, "likes", thai);

        // Publish async events via NATS JetStream.
        publisher.publish(new EntityEvent(
                EntityEvent.Type.ENTITY_UPSERTED, app.id(), "restaurants", thai.uuid(), thai.version()));
        publisher.publish(new EntityEvent(
                EntityEvent.Type.ENTITY_UPSERTED, app.id(), "users", dave.uuid(), dave.version()));
        publisher.publish(new EntityEvent(
                EntityEvent.Type.EDGE_MUTATED, app.id(), "restaurants", thai.uuid(), thai.version()));

        // Wait up to 8s for NATS worker + 1s Solr autoSoftCommit.
        SolrDocument indexedThai = awaitSingleHit(
                "app_id_s:" + app.id() + " AND col_s:restaurants AND p.address.city_s:raleigh AND p.open_b:true");
        assertThat(indexedThai.getFieldValue("entity_id_s")).isEqualTo(thai.uuid().toString());
        assertThat(indexedThai.getFieldValues("edges_in_ss")).containsExactly("likes:" + dave.uuid());

        // Update Thai Villa to version 2 via CQL and verify version-guard rejects stale version 1.
        Entity updatedThai = entities.update(app.id(), "restaurants", thai.uuid().toString(),
                MAPPER.createObjectNode().put("rating", 4.9));
        assertThat(updatedThai.version()).isEqualTo(2L);

        IndexDocument v2Doc = indexer.toDocument(app.id(), updatedThai, List.of("likes:" + dave.uuid()), List.of());
        assertThat(searchBackend.indexer().upsertBatch(List.of(v2Doc), true).upserted()).isEqualTo(1);

        IndexDocument staleV1Doc = indexer.toDocument(app.id(), thai, List.of(), List.of());
        IndexBatchResult staleResult = searchBackend.indexer().upsertBatch(List.of(staleV1Doc), true);
        assertThat(staleResult.skippedStale()).isEqualTo(1);
        assertThat(staleResult.upserted()).isZero();

        SolrDocument afterStale = awaitSingleHit(
                "id:\"" + SolrDocumentIds.of(app.id(), thai.uuid()) + "\"");
        assertThat(((Number) afterStale.getFieldValue("version_l")).longValue()).isEqualTo(2L);

        // Publish malformed JSON to verify DLQ routing does not block valid events.
        long dlqBefore = worker.dlqCount();
        nats.jetStream().publish(
                NatsStreams.subjectFor(EntityEvent.Type.ENTITY_UPSERTED),
                "not-json".getBytes(StandardCharsets.UTF_8));
        awaitTrue(() -> worker.dlqCount() >= dlqBefore + 1);

        JetStreamSubscription dlqSub = nats.jetStream().subscribe(
                NatsStreams.DLQ_WILDCARD,
                PullSubscribeOptions.builder()
                        .stream(NatsStreams.DLQ_STREAM)
                        .configuration(ConsumerConfiguration.builder().durable("it-dlq-reader").build())
                        .build());
        List<Message> dlqMessages = dlqSub.fetch(5, Duration.ofSeconds(2));
        assertThat(dlqMessages).isNotEmpty();
        assertThat(new String(dlqMessages.getFirst().getData(), StandardCharsets.UTF_8))
                .isEqualTo("not-json");
        dlqMessages.forEach(Message::ack);
        dlqSub.unsubscribe();

        // Wipe Solr completely and rebuild from Cassandra via reindexApp.
        solrClient.deleteByQuery(SOLR_COLLECTION, "*:*");
        solrClient.commit(SOLR_COLLECTION, false, false, true);
        assertThat(solrClient.query(SOLR_COLLECTION, new SolrQuery("*:*")).getResults().getNumFound())
                .isZero();

        ReindexResult reindex = indexer.reindexApp(app.id(), 10);
        assertThat(reindex.indexed()).isEqualTo(2L);
        assertThat(reindex.collections()).isEqualTo(2);

        SolrDocument restoredThai = awaitSingleHit(
                "app_id_s:" + app.id() + " AND p.name_txt:Thai AND edges_in_ss:\"likes:" + dave.uuid() + "\"");
        assertThat(((Number) restoredThai.getFieldValue("version_l")).longValue()).isEqualTo(2L);
    }

    private static SolrDocument awaitSingleHit(String queryStr) throws Exception {
        long deadline = System.currentTimeMillis() + 10_000;
        while (System.currentTimeMillis() < deadline) {
            QueryResponse resp = solrClient.query(SOLR_COLLECTION,
                    new SolrQuery(queryStr).setFields("*", "version_l"));
            if (resp.getResults().getNumFound() == 1) {
                return resp.getResults().getFirst();
            }
            Thread.sleep(150);
        }
        QueryResponse last = solrClient.query(SOLR_COLLECTION, new SolrQuery(queryStr));
        throw new AssertionError("Expected 1 Solr hit for [" + queryStr + "] but got "
                + last.getResults().getNumFound());
    }

    private static void awaitTrue(java.util.function.BooleanSupplier condition) throws InterruptedException {
        long deadline = System.currentTimeMillis() + 8_000;
        while (System.currentTimeMillis() < deadline) {
            if (condition.getAsBoolean()) {
                return;
            }
            Thread.sleep(100);
        }
        assertThat(condition.getAsBoolean()).isTrue();
    }

    private static Path resolveSolrConfigDir() {
        Path nested = Path.of("../solr/configset/losergrid/conf");
        if (Files.isDirectory(nested)) {
            return nested.toAbsolutePath().normalize();
        }
        return Path.of("solr/configset/losergrid/conf").toAbsolutePath().normalize();
    }
}
