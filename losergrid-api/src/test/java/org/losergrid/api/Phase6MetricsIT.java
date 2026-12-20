package org.losergrid.api;

import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.equalTo;

import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.TestProfile;
import io.restassured.http.ContentType;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** Verifies that /q/metrics exposes the documented LoserGrid metrics after a write and a query. */
@QuarkusTest
@TestProfile(FullStackTestProfile.class)
class Phase6MetricsIT {

    @Test
    void metricsEndpointExposesCustomMetricsAfterWriteAndQuery() throws Exception {
        given().contentType(ContentType.JSON).body(Map.of("organization", "MetricsOrg"))
                .when().post("/management/organizations").then().statusCode(200);
        given().contentType(ContentType.JSON).body(Map.of("name", "app"))
                .when().post("/management/orgs/metricsorg/apps").then().statusCode(200);
        given().contentType(ContentType.JSON).body(Map.of("name", "ThaiVilla", "cuisine", "thai"))
                .when().post("/metricsorg/app/restaurants").then().statusCode(200);

        // Query until the async indexer has caught up; this also exercises the Solr query timer.
        long deadline = System.currentTimeMillis() + 20_000;
        int count = 0;
        while (System.currentTimeMillis() < deadline) {
            count = given().queryParam("ql", "cuisine = 'thai'")
                    .when().get("/metricsorg/app/restaurants")
                    .then().statusCode(200).extract().path("count");
            if (count == 1) {
                break;
            }
            Thread.sleep(250);
        }
        assertThat(count).isEqualTo(1);

        // The indexer records lag after it acks, so allow a moment for that too.
        String metrics = "";
        deadline = System.currentTimeMillis() + 10_000;
        while (System.currentTimeMillis() < deadline) {
            metrics = given().when().get("/q/metrics").then().statusCode(200).extract().asString();
            if (metrics.contains("losergrid_indexer_lag_ms_count")
                    && metrics.contains("losergrid_indexer_documents_indexed_total")) {
                break;
            }
            Thread.sleep(250);
        }

        assertThat(metrics)
                .contains("http_server_requests_seconds_bucket")
                .contains("losergrid_indexer_lag_ms_count")
                .contains("losergrid_indexer_lag_ms_bucket")
                .contains("losergrid_indexer_documents_indexed_total")
                .contains("losergrid_indexer_failures_total")
                .contains("losergrid_search_query_seconds_count{backend=\"solr\",outcome=\"success\"")
                .contains("losergrid_nats_publish_seconds_count{outcome=\"success\"")
                .contains("losergrid_session_cql_requests_seconds_bucket");
        assertThat(metrics).doesNotContain("metricsorg").doesNotContain("restaurants\"");

        // Health stays up with the observability extensions on the classpath.
        given().when().get("/q/health/ready").then().statusCode(200).body("status", equalTo("UP"));
    }
}
