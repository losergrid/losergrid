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
import org.apache.solr.client.solrj.SolrQuery;
import org.apache.solr.client.solrj.response.QueryResponse;
import org.apache.solr.common.SolrDocument;
import org.junit.jupiter.api.Test;
import org.losergrid.api.config.IndexingPipeline;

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
                .body("checks.find { it.name == 'solr' }.status", equalTo("UP"))
                .body("checks.find { it.name == 'nats' }.status", equalTo("UP"));

        // 2. Create org + app, restaurants, user, and graph edge
        given()
                .contentType(ContentType.JSON)
                .body(Map.of("organization", "SearchOrg"))
                .when().post("/management/organizations")
                .then()
                .statusCode(200);

        String appId = given()
                .contentType(ContentType.JSON)
                .body(Map.of("name", "Eats"))
                .when().post("/management/orgs/searchorg/apps")
                .then()
                .statusCode(200)
                .extract().path("data.application.uuid");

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

        // 3. Poll Solr and verify async indexing + geo search + edges_in_ss
        SolrQuery geoAndEdgeQuery = new SolrQuery(
                "app_id_s:" + appId + " AND p.address.city_s:raleigh AND edges_in_ss:\"likes:" + daveId + "\"")
                .addFilterQuery("{!geofilt sfield=p.location_p pt=35.78,-78.64 d=5}")
                .setFields("*");
        SolrDocument hit = awaitNumFound(geoAndEdgeQuery, 1).getResults().getFirst();
        assertThat(hit.getFieldValue("entity_id_s")).isEqualTo(thaiId);
        assertThat(hit.getFieldValue("p.name_txt")).isEqualTo("ThaiVilla");

        awaitNumFound(new SolrQuery("app_id_s:" + appId + " AND col_s:restaurants"), 2);

        // 4. Delete PastaHouse via REST and verify async removal from Solr
        given()
                .when().delete("/searchorg/eats/restaurants/" + pastaId)
                .then()
                .statusCode(200);

        awaitNumFound(new SolrQuery("app_id_s:" + appId + " AND entity_id_s:" + pastaId), 0);

        // 5. Wipe Solr completely, trigger POST /management/apps/{id}/reindex, verify 100% restored
        indexing.solrClient().deleteByQuery(indexing.solrCollection(), "*:*");
        indexing.solrClient().commit(indexing.solrCollection(), false, false, true);
        assertThat(indexing.solrClient()
                .query(indexing.solrCollection(), new SolrQuery("*:*"))
                .getResults().getNumFound()).isZero();

        given()
                .when().post("/management/apps/" + appId + "/reindex")
                .then()
                .statusCode(200)
                .body("status", equalTo("ok"))
                .body("data.reindex.appId", equalTo(appId))
                .body("data.reindex.indexed", equalTo(2))
                .body("data.reindex.collections", equalTo(2));

        SolrDocument restored = awaitNumFound(geoAndEdgeQuery, 1).getResults().getFirst();
        assertThat(restored.getFieldValue("entity_id_s")).isEqualTo(thaiId);
        assertThat(awaitNumFound(new SolrQuery("app_id_s:" + appId), 2).getResults().getNumFound())
                .isEqualTo(2L);
    }

    private QueryResponse awaitNumFound(SolrQuery query, long expected) throws Exception {
        long deadline = System.currentTimeMillis() + 10_000;
        while (System.currentTimeMillis() < deadline) {
            QueryResponse resp = indexing.solrClient().query(indexing.solrCollection(), query);
            if (resp.getResults().getNumFound() == expected) {
                return resp;
            }
            Thread.sleep(150);
        }
        QueryResponse last = indexing.solrClient().query(indexing.solrCollection(), query);
        throw new AssertionError("Expected " + expected + " Solr hits for [" + query + "] but got "
                + last.getResults().getNumFound());
    }
}
