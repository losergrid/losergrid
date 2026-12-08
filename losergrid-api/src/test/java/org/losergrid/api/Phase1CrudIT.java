package org.losergrid.api;

import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.greaterThan;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.notNullValue;
import static org.hamcrest.Matchers.nullValue;

import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.TestProfile;
import io.restassured.http.ContentType;
import io.restassured.response.Response;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

@QuarkusTest
@TestProfile(CassandraTestProfile.class)
class Phase1CrudIT {

    @Test
    void endToEndManagementEntityCrudAndPagination() {
        // 1. Health readiness includes Cassandra UP
        given()
                .when().get("/q/health/ready")
                .then()
                .statusCode(200)
                .body("status", equalTo("UP"))
                .body("checks.find { it.name == 'cassandra' }.status", equalTo("UP"));

        // 2. Organization create, duplicate 409, list & get
        given()
                .contentType(ContentType.JSON)
                .body(Map.of("organization", "SnoopDave"))
                .when().post("/management/organizations")
                .then()
                .statusCode(200)
                .body("status", equalTo("ok"))
                .body("data.organization.name", equalTo("snoopdave"))
                .body("data.organization.uuid", notNullValue());

        given()
                .contentType(ContentType.JSON)
                .body(Map.of("name", "snoopdave"))
                .when().post("/management/organizations")
                .then()
                .statusCode(409)
                .body("error", equalTo("organization_exists"));

        given()
                .when().get("/management/organizations")
                .then()
                .statusCode(200)
                .body("data.organizations.name", hasItem("snoopdave"));

        given()
                .when().get("/management/organizations/snoopdave")
                .then()
                .statusCode(200)
                .body("data.organization.name", equalTo("snoopdave"));

        // 3. Application create, missing org 404, duplicate 409, list & get
        given()
                .contentType(ContentType.JSON)
                .body(Map.of("name", "sandbox"))
                .when().post("/management/orgs/nonexistent/apps")
                .then()
                .statusCode(404)
                .body("error", equalTo("organization_not_found"));

        String appId = given()
                .contentType(ContentType.JSON)
                .body(Map.of("name", "Eats"))
                .when().post("/management/orgs/snoopdave/apps")
                .then()
                .statusCode(200)
                .body("data.application.name", equalTo("eats"))
                .body("data.application.orgName", equalTo("snoopdave"))
                .extract().path("data.application.uuid");

        given()
                .contentType(ContentType.JSON)
                .body(Map.of("name", "eats"))
                .when().post("/management/orgs/snoopdave/apps")
                .then()
                .statusCode(409)
                .body("error", equalTo("application_exists"));

        given()
                .when().get("/management/orgs/snoopdave/apps")
                .then()
                .statusCode(200)
                .body("data.applications.name", hasItem("eats"));

        given()
                .when().get("/management/orgs/snoopdave/apps/eats")
                .then()
                .statusCode(200)
                .body("data.application.uuid", equalTo(appId));

        // 4. POST restaurant with nested JSON -> Usergrid envelope
        Map<String, Object> restaurant = Map.of(
                "name", "ThaiVilla",
                "cuisine", "thai",
                "rating", 4.8,
                "tags", List.of("thai", "curry"),
                "address", Map.of("city", "Raleigh"),
                "location", Map.of("latitude", 35.7796, "longitude", -78.6382));

        String restaurantId = given()
                .contentType(ContentType.JSON)
                .body(restaurant)
                .when().post("/snoopdave/eats/restaurants")
                .then()
                .statusCode(200)
                .body("action", equalTo("post"))
                .body("application", equalTo(appId))
                .body("path", equalTo("/restaurants"))
                .body("count", equalTo(1))
                .body("entities[0].uuid", notNullValue())
                .body("entities[0].type", equalTo("restaurant"))
                .body("entities[0].name", equalTo("ThaiVilla"))
                .body("entities[0].created", greaterThan(0L))
                .body("entities[0].modified", greaterThan(0L))
                .body("entities[0].address.city", equalTo("Raleigh"))
                .extract().path("entities[0].uuid");

        given()
                .when().get("/snoopdave/eats/restaurants/" + restaurantId)
                .then()
                .statusCode(200)
                .body("entities[0].metadata.path", equalTo("/restaurants/" + restaurantId));

        // 5. Duplicate name -> 409
        given()
                .contentType(ContentType.JSON)
                .body(Map.of("name", "thaivilla"))
                .when().post("/snoopdave/eats/restaurants")
                .then()
                .statusCode(409)
                .body("error", equalTo("entity_unique_property_exists"));

        // 6. GET by UUID and case-insensitive name
        given()
                .when().get("/snoopdave/eats/restaurants/" + restaurantId)
                .then()
                .statusCode(200)
                .body("entities[0].uuid", equalTo(restaurantId));

        given()
                .when().get("/snoopdave/eats/restaurants/THAIVILLA")
                .then()
                .statusCode(200)
                .body("entities[0].uuid", equalTo(restaurantId));

        // 7. PUT merge update (preserve untouched, update changed, remove null, rename unique key)
        given()
                .contentType(ContentType.JSON)
                .body("""
                        {"name": "BangkokBistro", "rating": 4.9, "tags": null}
                        """)
                .when().put("/snoopdave/eats/restaurants/thaivilla")
                .then()
                .statusCode(200)
                .body("action", equalTo("put"))
                .body("entities[0].uuid", equalTo(restaurantId))
                .body("entities[0].name", equalTo("BangkokBistro"))
                .body("entities[0].cuisine", equalTo("thai"))
                .body("entities[0].rating", equalTo(4.9f))
                .body("entities[0].tags", nullValue());

        given()
                .when().get("/snoopdave/eats/restaurants/thaivilla")
                .then()
                .statusCode(404);

        given()
                .contentType(ContentType.JSON)
                .body(Map.of("name", "thaivilla"))
                .when().post("/snoopdave/eats/restaurants")
                .then()
                .statusCode(200);

        // 8. Users collection enforces username + email unique keys
        String daveId = given()
                .contentType(ContentType.JSON)
                .body(Map.of("username", "dave", "email", "Dave@Example.com"))
                .when().post("/snoopdave/eats/users")
                .then()
                .statusCode(200)
                .body("entities[0].type", equalTo("user"))
                .extract().path("entities[0].uuid");

        given()
                .when().get("/snoopdave/eats/users/dave")
                .then()
                .statusCode(200)
                .body("entities[0].uuid", equalTo(daveId));

        given()
                .when().get("/snoopdave/eats/users/dave@example.com")
                .then()
                .statusCode(200)
                .body("entities[0].uuid", equalTo(daveId));

        given()
                .contentType(ContentType.JSON)
                .body(Map.of("username", "other", "email", "dave@example.com"))
                .when().post("/snoopdave/eats/users")
                .then()
                .statusCode(409)
                .body("error", equalTo("entity_unique_property_exists"));

        // 9. Batch POST + cursor pagination over 25 entities with limit=7
        List<Map<String, Object>> batch = new ArrayList<>();
        for (int i = 0; i < 25; i++) {
            batch.add(Map.of("name", "widget-" + i, "index", i));
        }
        given()
                .contentType(ContentType.JSON)
                .body(batch)
                .when().post("/snoopdave/eats/widgets")
                .then()
                .statusCode(200)
                .body("count", equalTo(25));

        Set<String> seenIds = new HashSet<>();
        String cursor = null;
        int pages = 0;
        do {
            var req = given().queryParam("limit", 7);
            if (cursor != null) {
                req = req.queryParam("cursor", cursor);
            }
            Response page = req.when().get("/snoopdave/eats/widgets")
                    .then()
                    .statusCode(200)
                    .extract().response();

            List<String> pageIds = page.path("entities.uuid");
            assertThat(pageIds.size()).isLessThanOrEqualTo(7);
            seenIds.addAll(pageIds);
            cursor = page.path("cursor");
            pages++;
            assertThat(pages).isLessThanOrEqualTo(20);
        } while (cursor != null);

        assertThat(seenIds).hasSize(25);

        // 10. DELETE entity -> returns deleted entity, subsequent GETs 404
        given()
                .when().delete("/snoopdave/eats/restaurants/bangkokbistro")
                .then()
                .statusCode(200)
                .body("action", equalTo("delete"))
                .body("entities[0].uuid", equalTo(restaurantId));

        given()
                .when().get("/snoopdave/eats/restaurants/" + restaurantId)
                .then()
                .statusCode(404);

        given()
                .when().get("/snoopdave/eats/restaurants/bangkokbistro")
                .then()
                .statusCode(404);
    }
}
