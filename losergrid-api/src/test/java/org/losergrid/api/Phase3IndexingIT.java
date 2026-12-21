package org.losergrid.api;

import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.equalTo;

import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.TestProfile;
import io.restassured.http.ContentType;
import jakarta.inject.Inject;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.losergrid.api.config.IndexingPipeline;
import org.losergrid.ql.QlParser;
import org.losergrid.ql.QueryScope;
import org.losergrid.ql.ast.QlQuery;
import org.losergrid.search.EntityRef;
import org.losergrid.search.SearchPage;

@QuarkusTest
@TestProfile(FullStackTestProfile.class)
class Phase3IndexingIT {

    @Inject
    IndexingPipeline indexing;

    @Test
    void asyncIndexingGeoSearchEdgeSyncDeleteAndFullReindex() throws Exception {
        // 1. All backing services report UP in readiness
        given()
                .when().get("/q/health/ready")
                .then()
                .statusCode(200)
                .body("status", equalTo("UP"))
                .body("checks.find { it.name == 'cassandra' }.status", equalTo("UP"))
                .body("checks.find { it.name == 'search' }.status", equalTo("UP"))
                .body("checks.find { it.name == 'search' }.data.backend", equalTo("solr"))
                .body("checks.find { it.name == 'nats' }.status", equalTo("UP"));

        // 2. Create org + app, restaurants, user, and graph edge
        given()
                .contentType(ContentType.JSON)
                .body(Map.of("organization", "SearchOrg"))
                .when().post("/management/organizations")
                .then()
                .statusCode(200);

        String appIdStr = given()
                .contentType(ContentType.JSON)
                .body(Map.of("name", "Eats"))
                .when().post("/management/orgs/searchorg/apps")
                .then()
                .statusCode(200)
                .extract().path("data.application.uuid");
        UUID appId = UUID.fromString(appIdStr);

        String thaiId = given()
                .contentType(ContentType.JSON)
                .body(Map.of(
                        "name", "ThaiVilla",
                        "cuisine", "thai",
                        "rating", 4.8,
                        "tags", List.of("thai", "curry"),
                        "address", Map.of("city", "Raleigh"),
                        "location", Map.of("latitude", 35.7796, "longitude", -78.6382)))
                .when().post("/searchorg/eats/restaurants")
                .then()
                .statusCode(200)
                .extract().path("entities[0].uuid");

        String pastaId = given()
                .contentType(ContentType.JSON)
                .body(Map.of(
                        "name", "PastaHouse",
                        "cuisine", "italian",
                        "rating", 4.2,
                        "address", Map.of("city", "Durham")))
                .when().post("/searchorg/eats/restaurants")
                .then()
                .statusCode(200)
                .extract().path("entities[0].uuid");

        String daveId = given()
                .contentType(ContentType.JSON)
                .body(Map.of("username", "dave", "email", "dave@search.dev"))
                .when().post("/searchorg/eats/users")
                .then()
                .statusCode(200)
                .extract().path("entities[0].uuid");

        given()
                .when().post("/searchorg/eats/users/dave/likes/restaurants/thaivilla")
                .then()
                .statusCode(200);

        // 3. Poll search backend and verify async indexing + geo search + outgoing edge scope
        QlQuery geoAndCityQl = QlParser.parseAst(
                "address.city = 'Raleigh' and location within 5000 of 35.78, -78.64");
        QueryScope likesScope = QueryScope.outgoingEdges(appId, UUID.fromString(daveId), "likes");
        List<EntityRef> geoEdgeHits = awaitHits(geoAndCityQl, likesScope, 1);
        assertThat(geoEdgeHits.getFirst().entityId()).isEqualTo(UUID.fromString(thaiId));

        QlQuery allQl = QlParser.parseAst("");
        QueryScope restaurantsScope = QueryScope.collection(appId, "restaurants");
        QueryScope usersScope = QueryScope.collection(appId, "users");
        awaitHits(allQl, restaurantsScope, 2);

        // 4. Delete PastaHouse via REST and verify async removal from search index
        given()
                .when().delete("/searchorg/eats/restaurants/" + pastaId)
                .then()
                .statusCode(200);

        awaitHits(QlParser.parseAst("uuid = " + pastaId), restaurantsScope, 0);

        // 5. Wipe app search docs, trigger POST /management/apps/{id}/reindex, verify 100% restored
        indexing.searchBackend().indexer().deleteApp(appId);
        indexing.searchBackend().indexer().commit();
        assertThat(indexing.searchBackend().queryEngine().execute(allQl, restaurantsScope, 10, null).hits())
                .isEmpty();
        assertThat(indexing.searchBackend().queryEngine().execute(allQl, usersScope, 10, null).hits())
                .isEmpty();

        given()
                .when().post("/management/apps/" + appIdStr + "/reindex")
                .then()
                .statusCode(200)
                .body("status", equalTo("ok"))
                .body("data.reindex.appId", equalTo(appIdStr))
                .body("data.reindex.indexed", equalTo(2))
                .body("data.reindex.collections", equalTo(2));

        List<EntityRef> restored = awaitHits(geoAndCityQl, likesScope, 1);
        assertThat(restored.getFirst().entityId()).isEqualTo(UUID.fromString(thaiId));
        assertThat(awaitHits(allQl, restaurantsScope, 1)).hasSize(1);
        assertThat(awaitHits(allQl, usersScope, 1)).hasSize(1);
    }

    private List<EntityRef> awaitHits(QlQuery ast, QueryScope scope, int expected) throws Exception {
        long deadline = System.currentTimeMillis() + 10_000;
        while (System.currentTimeMillis() < deadline) {
            SearchPage page = indexing.searchBackend().queryEngine().execute(ast, scope, 10, null);
            if (page.hits().size() == expected) {
                return page.hits();
            }
            Thread.sleep(150);
        }
        SearchPage last = indexing.searchBackend().queryEngine().execute(ast, scope, 10, null);
        throw new AssertionError("Expected " + expected + " search hits for [" + ast + "] in " + scope
                + " but got " + last.hits().size());
    }
}
