package org.losergrid.search.contract;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.losergrid.core.exception.BadRequestException;
import org.losergrid.core.index.JsonFlattener;
import org.losergrid.core.model.Entity;
import org.losergrid.ql.QlParser;
import org.losergrid.ql.QueryScope;
import org.losergrid.ql.ast.QlQuery;
import org.losergrid.search.EntityRef;
import org.losergrid.search.IndexBatchResult;
import org.losergrid.search.IndexDocument;
import org.losergrid.search.IndexDocumentId;
import org.losergrid.search.SearchBackend;
import org.losergrid.search.SearchHealth;
import org.losergrid.search.SearchPage;

/**
 * Shared 7-point contract test suite that every {@link SearchBackend} implementation must pass:
 *
 * <ol>
 *   <li>Dynamic schemaless fields and mixed-type same-property entities</li>
 *   <li>{@code ql} predicates, operators, full-text/wildcard {@code contains}, and system fields</li>
 *   <li>Geo-spatial {@code within} radius filtering</li>
 *   <li>Multi-field sorting and deterministic deep cursor pagination</li>
 *   <li>Tenant ({@code appId}), collection, and graph-edge scoping</li>
 *   <li>Out-of-order version guard, 200-doc large batches, and deletes</li>
 *   <li>Health check, isolated {@code deleteApp}, and full app re-index</li>
 * </ol>
 */
public abstract class AbstractSearchBackendContractIT {

    protected static final ObjectMapper MAPPER = new ObjectMapper();
    protected static final JsonFlattener FLATTENER = new JsonFlattener();

    protected abstract SearchBackend backend();

    @Test
    void dynamicSchemalessFieldsAndMixedTypes() {
        UUID appId = UUID.randomUUID();
        QueryScope scope = QueryScope.collection(appId, "items");

        ObjectNode priced = MAPPER.createObjectNode();
        priced.put("name", "Thai Curry");
        priced.put("price", 12);
        priced.put("rating", 4.8);
        priced.put("open", true);
        priced.put("openedAt", "2026-06-15T12:00:00Z");
        priced.putArray("tags").add("spicy").add("dinner");
        priced.putObject("address").put("city", "Raleigh");

        ObjectNode freeItem = MAPPER.createObjectNode();
        freeItem.put("name", "Water");
        freeItem.put("price", "free");
        freeItem.put("open", false);
        freeItem.putObject("address").put("city", "Durham");

        IndexDocument pricedDoc = doc(appId, "items", "item", UUID.randomUUID(), 1L, priced);
        IndexDocument freeDoc = doc(appId, "items", "item", UUID.randomUUID(), 1L, freeItem);
        backend().indexer().upsertBatch(List.of(pricedDoc, freeDoc), true);

        // Case-insensitive string, nested path, boolean, ISO date, array membership
        assertThat(queryIds("address.city = 'raleigh' and open = true and tags = 'spicy'", scope))
                .containsExactly(pricedDoc.entityId());
        assertThat(queryIds("openedAt >= '2026-06-01T00:00:00Z' and openedAt < '2026-07-01T00:00:00Z'", scope))
                .containsExactly(pricedDoc.entityId());

        // Same property ("price") with numeric vs string values in the same collection
        assertThat(queryIds("price = 12", scope)).containsExactly(pricedDoc.entityId());
        assertThat(queryIds("price = 'free'", scope)).containsExactly(freeDoc.entityId());
    }

    @Test
    void rejectsInvalidQueryBeforeAnythingIsIndexed() {
        QueryScope scope = QueryScope.collection(UUID.randomUUID(), "items");
        assertThatThrownBy(() -> queryIds("open > true", scope)).isInstanceOf(BadRequestException.class);
        assertThatThrownBy(() -> queryIds("created = 'not-a-date'", scope)).isInstanceOf(BadRequestException.class);
    }

    @Test
    void qlPredicatesOperatorsAndContains() {
        UUID appId = UUID.randomUUID();
        QueryScope scope = QueryScope.collection(appId, "restaurants");

        Instant t1 = Instant.parse("2026-01-10T10:00:00Z");
        Instant t2 = Instant.parse("2026-02-10T10:00:00Z");

        ObjectNode thaiProps = MAPPER.createObjectNode()
                .put("name", "Thai Villa")
                .put("cuisine", "thai")
                .put("rating", 5)
                .put("description", "Authentic spicy noodles downtown");
        ObjectNode pastaProps = MAPPER.createObjectNode()
                .put("name", "Pasta House")
                .put("cuisine", "italian")
                .put("rating", 4.2)
                .put("description", "Fresh handmade pasta");

        IndexDocument thai = doc(appId, "restaurants", "restaurant", UUID.randomUUID(), 1L, t1, t1, thaiProps, List.of(), List.of());
        IndexDocument pasta = doc(appId, "restaurants", "restaurant", UUID.randomUUID(), 1L, t2, t2, pastaProps, List.of(), List.of());
        backend().indexer().upsertBatch(List.of(thai, pasta), true);

        // Decimal comparison matching integer field (rating = 5 > 4.5)
        assertThat(queryIds("rating > 4.5", scope)).containsExactly(thai.entityId());
        assertThat(queryIds("rating >= 4.2 and rating < 5", scope)).containsExactly(pasta.entityId());

        // !=, or, not
        assertThat(queryIds("cuisine != 'thai'", scope)).containsExactly(pasta.entityId());
        assertThat(queryIds("cuisine = 'thai' or cuisine = 'italian'", scope))
                .containsExactlyInAnyOrder(thai.entityId(), pasta.entityId());
        assertThat(queryIds("not cuisine = 'italian'", scope)).containsExactly(thai.entityId());

        // Full-text phrase and prefix wildcard contains
        assertThat(queryIds("description contains 'spicy noodles'", scope)).containsExactly(thai.entityId());
        assertThat(queryIds("name contains 'Thai*'", scope)).containsExactly(thai.entityId());

        // System fields: uuid, type, created
        assertThat(queryIds("uuid = " + thai.entityId(), scope)).containsExactly(thai.entityId());
        assertThat(queryIds("type = 'restaurant' and created >= '2026-02-01T00:00:00Z'", scope))
                .containsExactly(pasta.entityId());
    }

    @Test
    void geoSpatialWithinRadius() {
        UUID appId = UUID.randomUUID();
        QueryScope scope = QueryScope.collection(appId, "places");

        ObjectNode raleigh = MAPPER.createObjectNode().put("name", "Raleigh Times");
        raleigh.putObject("location").put("latitude", 35.7796).put("longitude", -78.6382);

        ObjectNode durham = MAPPER.createObjectNode().put("name", "Durham Cafe");
        durham.putObject("location").put("latitude", 35.9940).put("longitude", -78.8986);

        IndexDocument raleighDoc = doc(appId, "places", "place", UUID.randomUUID(), 1L, raleigh);
        IndexDocument durhamDoc = doc(appId, "places", "place", UUID.randomUUID(), 1L, durham);
        backend().indexer().upsertBatch(List.of(raleighDoc, durhamDoc), true);

        assertThat(queryIds("location within 5000 of 35.78, -78.64", scope))
                .containsExactly(raleighDoc.entityId());
        assertThat(queryIds("location within 50000 of 35.78, -78.64", scope))
                .containsExactlyInAnyOrder(raleighDoc.entityId(), durhamDoc.entityId());
    }

    @Test
    void sortingAndDeepCursorPagination() {
        UUID appId = UUID.randomUUID();
        QueryScope scope = QueryScope.collection(appId, "scores");

        List<IndexDocument> docs = new ArrayList<>();
        List<UUID> expectedOrder = new ArrayList<>();
        for (int i = 1; i <= 5; i++) {
            UUID id = UUID.randomUUID();
            ObjectNode props = MAPPER.createObjectNode().put("rank", i).put("label", "item-" + i);
            docs.add(doc(appId, "scores", "score", id, 1L, props));
            expectedOrder.add(id);
        }
        backend().indexer().upsertBatch(docs, true);

        QlQuery ast = QlParser.parseAst("rank >= 1 order by rank asc");
        List<UUID> collected = new ArrayList<>();
        String cursor = null;
        int pages = 0;
        do {
            SearchPage page = backend().queryEngine().execute(ast, scope, 2, cursor);
            page.hits().forEach(ref -> collected.add(ref.entityId()));
            pages++;
            cursor = resolveNextCursor(ast, scope, page);
        } while (cursor != null);

        assertThat(pages).isEqualTo(3);
        assertThat(collected).containsExactlyElementsOf(expectedOrder);

        // Exact-multiple page boundary (4 matching items, limit = 2) must terminate with null cursor after page 2
        QlQuery fourAst = QlParser.parseAst("rank <= 4 order by rank asc");
        SearchPage p1 = backend().queryEngine().execute(fourAst, scope, 2, null);
        String c1 = resolveNextCursor(fourAst, scope, p1);
        assertThat(c1).isNotNull();
        SearchPage p2 = backend().queryEngine().execute(fourAst, scope, 2, c1);
        assertThat(p2.hits()).hasSize(2);
        assertThat(resolveNextCursor(fourAst, scope, p2)).isNull();
    }

    @Test
    void tenantCollectionAndGraphEdgeScoping() {
        UUID appA = UUID.randomUUID();
        UUID appB = UUID.randomUUID();
        UUID alice = UUID.randomUUID();
        UUID restaurant = UUID.randomUUID();
        UUID cafe = UUID.randomUUID();
        UUID otherAppRestaurant = UUID.randomUUID();

        Instant now = Instant.now();
        IndexDocument aliceDoc = doc(appA, "users", "user", alice, 1L, now, now,
                MAPPER.createObjectNode().put("username", "alice"),
                List.of(),
                List.of("likes:" + restaurant));
        IndexDocument restDoc = doc(appA, "restaurants", "restaurant", restaurant, 1L, now, now,
                MAPPER.createObjectNode().put("name", "Bida Manda"),
                List.of("likes:" + alice),
                List.of());
        IndexDocument cafeDoc = doc(appA, "cafes", "cafe", cafe, 1L, now, now,
                MAPPER.createObjectNode().put("name", "Jubala"),
                List.of(),
                List.of());
        IndexDocument appBDoc = doc(appB, "restaurants", "restaurant", otherAppRestaurant, 1L, now, now,
                MAPPER.createObjectNode().put("name", "Bida Manda"),
                List.of(),
                List.of());

        backend().indexer().upsertBatch(List.of(aliceDoc, restDoc, cafeDoc, appBDoc), true);

        // Tenant & collection isolation
        assertThat(queryIds("", QueryScope.collection(appA, "restaurants"))).containsExactly(restaurant);
        assertThat(queryIds("", QueryScope.collection(appB, "restaurants"))).containsExactly(otherAppRestaurant);
        assertThat(queryIds("", QueryScope.collection(appA, "cafes"))).containsExactly(cafe);

        // Directed graph edge scopes
        assertThat(queryIds("", QueryScope.outgoingEdges(appA, alice, "likes"))).containsExactly(restaurant);
        assertThat(queryIds("", QueryScope.incomingEdges(appA, restaurant, "likes"))).containsExactly(alice);
        assertThat(queryIds("", QueryScope.outgoingEdges(appB, alice, "likes"))).isEmpty();
    }

    @Test
    void versionGuardDeletesAndLargeBatch() {
        UUID appId = UUID.randomUUID();
        QueryScope scope = QueryScope.collection(appId, "things");

        UUID targetId = UUID.randomUUID();
        IndexDocument v2 = doc(appId, "things", "thing", targetId, 2L,
                MAPPER.createObjectNode().put("title", "version two"));
        assertThat(backend().indexer().upsertBatch(List.of(v2), true).upserted()).isEqualTo(1);

        // Stale v1 must be rejected without overwriting v2
        IndexDocument staleV1 = doc(appId, "things", "thing", targetId, 1L,
                MAPPER.createObjectNode().put("title", "version one"));
        IndexBatchResult staleResult = backend().indexer().upsertBatch(List.of(staleV1), true);
        assertThat(staleResult.upserted()).isZero();
        assertThat(staleResult.skippedStale()).isEqualTo(1);
        assertThat(queryIds("title = 'version two'", scope)).containsExactly(targetId);
        assertThat(queryIds("title = 'version one'", scope)).isEmpty();

        // Large batch (200 documents, including 1 stale version) must succeed without URI-length errors
        List<IndexDocument> largeBatch = new ArrayList<>(200);
        for (int i = 0; i < 199; i++) {
            largeBatch.add(doc(appId, "things", "thing", UUID.randomUUID(), 1L,
                    MAPPER.createObjectNode().put("batch", "large")));
        }
        largeBatch.add(staleV1);
        IndexBatchResult largeResult = backend().indexer().upsertBatch(largeBatch, true);
        assertThat(largeResult.upserted()).isEqualTo(199);
        assertThat(largeResult.skippedStale()).isEqualTo(1);

        // Delete removes document
        int deleted = backend().indexer().deleteBatch(List.of(new IndexDocumentId(appId, targetId)), true);
        assertThat(deleted).isEqualTo(1);
        assertThat(queryIds("uuid = " + targetId, scope)).isEmpty();
    }

    @Test
    void fullAppDeleteReindexAndHealth() {
        SearchHealth health = backend().health();
        assertThat(health.up()).isTrue();
        assertThat(health.backend()).isEqualTo(backend().name());

        UUID appA = UUID.randomUUID();
        UUID appB = UUID.randomUUID();
        IndexDocument docA = doc(appA, "books", "book", UUID.randomUUID(), 1L,
                MAPPER.createObjectNode().put("title", "Dune"));
        IndexDocument docB = doc(appB, "books", "book", UUID.randomUUID(), 1L,
                MAPPER.createObjectNode().put("title", "Foundation"));
        backend().indexer().upsertBatch(List.of(docA, docB), true);

        // Deleting appA must not touch appB
        backend().indexer().deleteApp(appA);
        backend().indexer().commit();
        assertThat(queryIds("", QueryScope.collection(appA, "books"))).isEmpty();
        assertThat(queryIds("", QueryScope.collection(appB, "books"))).containsExactly(docB.entityId());

        // Re-indexing appA via upsertReindexBatch + commit restores queryability
        assertThat(backend().indexer().upsertReindexBatch(List.of(docA))).isEqualTo(1);
        backend().indexer().commit();
        assertThat(queryIds("title = 'dune'", QueryScope.collection(appA, "books")))
                .containsExactly(docA.entityId());
    }

    protected List<UUID> queryIds(String ql, QueryScope scope) {
        QlQuery ast = QlParser.parseAst(ql);
        SearchPage page = backend().queryEngine().execute(ast, scope, 50, null);
        return page.hits().stream().map(EntityRef::entityId).toList();
    }

    private String resolveNextCursor(QlQuery ast, QueryScope scope, SearchPage page) {
        String cursor = page.nextCursor();
        if (cursor == null || page.cursorVerified()) {
            return cursor;
        }
        return backend().queryEngine().hasMore(ast, scope, cursor) ? cursor : null;
    }

    protected static IndexDocument doc(
            UUID appId, String collection, String type, UUID entityId, long version, ObjectNode props) {
        Instant now = Instant.now();
        return doc(appId, collection, type, entityId, version, now, now, props, List.of(), List.of());
    }

    protected static IndexDocument doc(
            UUID appId,
            String collection,
            String type,
            UUID entityId,
            long version,
            Instant created,
            Instant modified,
            ObjectNode props,
            List<String> edgesIn,
            List<String> edgesOut) {
        Entity entity = new Entity(entityId, collection, type, null, version, created, modified, props);
        Map<String, Object> flat = FLATTENER.flatten(entity.properties());
        return IndexDocument.fromEntity(appId, entity, flat, edgesIn, edgesOut);
    }
}
