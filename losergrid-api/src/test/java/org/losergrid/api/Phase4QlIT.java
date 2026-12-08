package org.losergrid.api;

import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.containsInAnyOrder;
import static org.hamcrest.Matchers.equalTo;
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
@TestProfile(FullStackTestProfile.class)
class Phase4QlIT {

    @Test
    void fullQlMatrixWithCursorsGeoSortingAndGraphQueries() throws Exception {
        // Setup org + two apps (to verify tenant isolation)
        given()
                .contentType(ContentType.JSON)
                .body(Map.of("organization", "QlOrg"))
                .when().post("/management/organizations")
                .then()
                .statusCode(200);

        given()
                .contentType(ContentType.JSON)
                .body(Map.of("name", "app1"))
                .when().post("/management/orgs/qlorg/apps")
                .then()
                .statusCode(200);

        given()
                .contentType(ContentType.JSON)
                .body(Map.of("name", "app2"))
                .when().post("/management/orgs/qlorg/apps")
                .then()
                .statusCode(200);

        // Seed restaurants with ?sync=true
        List<Map<String, Object>> restaurants = List.of(
                Map.of(
                        "name", "ThaiVilla",
                        "cuisine", "thai",
                        "rating", 4.8,
                        "open", true,
                        "seats", 40,
                        "description", "Authentic spicy noodles and curries",
                        "tags", List.of("thai", "curry", "spicy"),
                        "address", Map.of("city", "Raleigh"),
                        "location", Map.of("latitude", 35.7796, "longitude", -78.6382)),
                Map.of(
                        "name", "ThaiExpress",
                        "cuisine", "thai",
                        "rating", 4.2,
                        "open", true,
                        "seats", "forty",
                        "description", "Quick curry bowls",
                        "tags", List.of("thai", "lunch"),
                        "address", Map.of("city", "Cary"),
                        "location", Map.of("latitude", 35.7915, "longitude", -78.7811)),
                Map.of(
                        "name", "BellaNapoli",
                        "cuisine", "italian",
                        "rating", 4.9,
                        "open", true,
                        "seats", 60,
                        "description", "Wood-fired pizza and pasta",
                        "tags", List.of("italian", "pizza"),
                        "address", Map.of("city", "Raleigh"),
                        "location", Map.of("latitude", 35.7850, "longitude", -78.6400)),
                Map.of(
                        "name", "ClosedBistro",
                        "cuisine", "french",
                        "rating", 3.8,
                        "open", false,
                        "seats", 25,
                        "description", "Classic bistro fare",
                        "tags", List.of("french"),
                        "address", Map.of("city", "Durham"),
                        "location", Map.of("latitude", 35.9940, "longitude", -78.8986)));

        given()
                .contentType(ContentType.JSON)
                .queryParam("sync", true)
                .body(restaurants)
                .when().post("/qlorg/app1/restaurants")
                .then()
                .statusCode(200)
                .body("count", equalTo(4));

        // 1. Nested properties + boolean and/or/not + comparison operators
        given()
                .queryParam("ql", "address.city = 'Raleigh' and (cuisine = 'thai' or rating >= 4.9) and not open = false")
                .when().get("/qlorg/app1/restaurants")
                .then()
                .statusCode(200)
                .body("count", equalTo(2))
                .body("entities.name", containsInAnyOrder("ThaiVilla", "BellaNapoli"));

        given()
                .queryParam("ql", "cuisine != 'italian' and rating gt 4.0 and rating lte 4.5")
                .when().get("/qlorg/app1/restaurants")
                .then()
                .statusCode(200)
                .body("count", equalTo(1))
                .body("entities[0].name", equalTo("ThaiExpress"));

        // 2. Arrays
        given()
                .queryParam("ql", "tags = 'curry'")
                .when().get("/qlorg/app1/restaurants")
                .then()
                .statusCode(200)
                .body("count", equalTo(1))
                .body("entities[0].name", equalTo("ThaiVilla"));

        given()
                .queryParam("ql", "tags contains 'cur*'")
                .when().get("/qlorg/app1/restaurants")
                .then()
                .statusCode(200)
                .body("count", equalTo(1))
                .body("entities[0].name", equalTo("ThaiVilla"));

        // 3. Full-text contains (wildcard + multi-word phrase)
        given()
                .queryParam("ql", "name contains 'thai*'")
                .when().get("/qlorg/app1/restaurants")
                .then()
                .statusCode(200)
                .body("count", equalTo(2))
                .body("entities.name", containsInAnyOrder("ThaiVilla", "ThaiExpress"));

        given()
                .queryParam("ql", "description contains 'spicy noodles'")
                .when().get("/qlorg/app1/restaurants")
                .then()
                .statusCode(200)
                .body("count", equalTo(1))
                .body("entities[0].name", equalTo("ThaiVilla"));

        // 4. Geo-radius within 5000m of downtown Raleigh
        given()
                .queryParam("ql", "location within 5000 of 35.78, -78.64 order by rating desc")
                .when().get("/qlorg/app1/restaurants")
                .then()
                .statusCode(200)
                .body("count", equalTo(2))
                .body("entities.name", contains("BellaNapoli", "ThaiVilla"));

        // 5. Dynamic type collision: seats = 40 vs seats = 'forty'
        given()
                .queryParam("ql", "seats = 40")
                .when().get("/qlorg/app1/restaurants")
                .then()
                .statusCode(200)
                .body("count", equalTo(1))
                .body("entities[0].name", equalTo("ThaiVilla"));

        given()
                .queryParam("ql", "seats = 'forty'")
                .when().get("/qlorg/app1/restaurants")
                .then()
                .statusCode(200)
                .body("count", equalTo(1))
                .body("entities[0].name", equalTo("ThaiExpress"));

        // 6. Multi-column order by (with and without field in WHERE)
        given()
                .queryParam("ql", "open = true order by cuisine asc, rating desc")
                .when().get("/qlorg/app1/restaurants")
                .then()
                .statusCode(200)
                .body("entities.name", contains("BellaNapoli", "ThaiVilla", "ThaiExpress"));

        given()
                .queryParam("ql", "select * order by rating desc")
                .when().get("/qlorg/app1/restaurants")
                .then()
                .statusCode(200)
                .body("entities.name", contains("BellaNapoli", "ThaiVilla", "ThaiExpress", "ClosedBistro"));

        // 7. Deep cursorMark pagination across 15 entities with limit=4
        List<Map<String, Object>> gadgets = new ArrayList<>();
        for (int i = 1; i <= 15; i++) {
            gadgets.add(Map.of("name", String.format("gadget-%02d", i), "score", i * 10));
        }
        given()
                .contentType(ContentType.JSON)
                .queryParam("sync", true)
                .body(gadgets)
                .when().post("/qlorg/app1/gadgets")
                .then()
                .statusCode(200);

        List<String> orderedNames = new ArrayList<>();
        String cursor = null;
        int pages = 0;
        do {
            var req = given().queryParam("ql", "score >= 10 order by score desc").queryParam("limit", 4);
            if (cursor != null) {
                req = req.queryParam("cursor", cursor);
            }
            Response page = req.when().get("/qlorg/app1/gadgets")
                    .then()
                    .statusCode(200)
                    .extract().response();

            List<String> names = page.path("entities.name");
            assertThat(names.size()).isLessThanOrEqualTo(4);
            orderedNames.addAll(names);
            cursor = page.path("cursor");
            pages++;
            assertThat(pages).isLessThanOrEqualTo(10);
        } while (cursor != null);

        assertThat(pages).isEqualTo(4);
        assertThat(orderedNames).hasSize(15);
        assertThat(new HashSet<>(orderedNames)).hasSize(15);
        assertThat(orderedNames.getFirst()).isEqualTo("gadget-15");
        assertThat(orderedNames.getLast()).isEqualTo("gadget-01");

        // 8 & 9. Graph connections + ?ql= (outgoing and incoming)
        given()
                .contentType(ContentType.JSON)
                .queryParam("sync", true)
                .body(List.of(
                        Map.of("username", "dave", "email", "dave@ql.dev", "address", Map.of("city", "Raleigh")),
                        Map.of("username", "hans", "email", "hans@ql.dev", "address", Map.of("city", "Munich")),
                        Map.of("username", "bob", "email", "bob@ql.dev", "address", Map.of("city", "Berlin"))))
                .when().post("/qlorg/app1/users")
                .then()
                .statusCode(200);

        given().when().post("/qlorg/app1/users/dave/following/users/hans").then().statusCode(200);
        given().when().post("/qlorg/app1/users/dave/following/users/bob").then().statusCode(200);
        given().when().post("/qlorg/app1/users/dave/likes/restaurants/thaivilla").then().statusCode(200);
        given().when().post("/qlorg/app1/users/dave/likes/restaurants/thaiexpress").then().statusCode(200);

        awaitQlCount("/qlorg/app1/users/dave/following", "address.city = 'Munich'", 1);
        given()
                .queryParam("ql", "address.city = 'Munich'")
                .when().get("/qlorg/app1/users/dave/following")
                .then()
                .statusCode(200)
                .body("count", equalTo(1))
                .body("entities[0].username", equalTo("hans"));

        awaitQlCount("/qlorg/app1/users/dave/likes", "rating >= 4.5 order by rating desc", 1);
        given()
                .queryParam("ql", "rating >= 4.5 order by rating desc")
                .when().get("/qlorg/app1/users/dave/likes")
                .then()
                .statusCode(200)
                .body("count", equalTo(1))
                .body("entities[0].name", equalTo("ThaiVilla"));

        awaitQlCount("/qlorg/app1/restaurants/thaivilla/connecting/likes", "username = 'dave'", 1);
        given()
                .queryParam("ql", "username = 'dave'")
                .when().get("/qlorg/app1/restaurants/thaivilla/connecting/likes")
                .then()
                .statusCode(200)
                .body("count", equalTo(1))
                .body("entities[0].username", equalTo("dave"));

        // 10. SELECT field projection
        given()
                .queryParam("ql", "select name, rating where cuisine = 'italian'")
                .when().get("/qlorg/app1/restaurants")
                .then()
                .statusCode(200)
                .body("count", equalTo(1))
                .body("entities[0].name", equalTo("BellaNapoli"))
                .body("entities[0].rating", equalTo(4.9f))
                .body("entities[0].cuisine", nullValue());

        // 11. Tenant isolation: app2 sees 0 restaurants
        given()
                .queryParam("ql", "cuisine = 'thai'")
                .when().get("/qlorg/app2/restaurants")
                .then()
                .statusCode(200)
                .body("count", equalTo(0));

        // 12. Invalid ql syntax -> 400 ql_syntax_error
        given()
                .queryParam("ql", "select * where rating >=")
                .when().get("/qlorg/app1/restaurants")
                .then()
                .statusCode(400)
                .body("error", equalTo("ql_syntax_error"));
    }

    private static void awaitQlCount(String path, String ql, int expectedCount) throws InterruptedException {
        long deadline = System.currentTimeMillis() + 10_000;
        while (System.currentTimeMillis() < deadline) {
            int count = given()
                    .queryParam("ql", ql)
                    .when().get(path)
                    .then()
                    .statusCode(200)
                    .extract().path("count");
            if (count == expectedCount) {
                return;
            }
            Thread.sleep(150);
        }
        given()
                .queryParam("ql", ql)
                .when().get(path)
                .then()
                .statusCode(200)
                .body("count", equalTo(expectedCount));
    }
}
