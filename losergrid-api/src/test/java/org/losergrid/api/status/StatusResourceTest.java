package org.losergrid.api.status;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.greaterThan;
import static org.hamcrest.Matchers.notNullValue;

import io.quarkus.test.junit.QuarkusTest;
import org.junit.jupiter.api.Test;

@QuarkusTest
class StatusResourceTest {

    @Test
    void statusReportsOk() {
        given()
                .when().get("/status")
                .then()
                .statusCode(200)
                .body("status", equalTo("ok"))
                .body("version", notNullValue())
                .body("timestamp", greaterThan(0L));
    }

    @Test
    void healthIsUp() {
        given()
                .when().get("/q/health")
                .then()
                .statusCode(200)
                .body("status", equalTo("UP"));
    }
}
