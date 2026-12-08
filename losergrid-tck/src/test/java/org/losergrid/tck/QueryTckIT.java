package org.losergrid.tck;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.containsInAnyOrder;
import static org.hamcrest.Matchers.equalTo;

import io.restassured.http.ContentType;
import io.restassured.response.Response;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** Asynchronous Solr indexing and the ql query language. */
class QueryTckIT extends TckSupport {

    private static Tenant t;

    @BeforeAll
    static void seed() {
        t = newTenant("ql");
        as(t.adminToken()).contentType(ContentType.JSON)
                .queryParam("sync", true)
                .body(List.of(
                        Map.of("name", "ThaiVilla", "cuisine", "thai", "rating", 4.8, "open", true,
                                "description", "Spicy noodles and curries", "tags", List.of("thai", "curry"),
                                "address", Map.of("city", "Raleigh"),
                                "location", Map.of("latitude", 35.7796, "longitude", -78.6382)),
                        Map.of("name", "ThaiExpress", "cuisine", "thai", "rating", 4.2, "open", false,
                                "description", "Quick lunch bowls", "tags", List.of("thai", "lunch"),
                                "address", Map.of("city", "Cary"),
                                "location", Map.of("latitude", 35.7915, "longitude", -78.7811)),
                        Map.of("name", "BellaNapoli", "cuisine", "italian", "rating", 4.9, "open", true,
                                "description", "Wood-fired pizza", "tags", List.of("pizza"),
                                "address", Map.of("city", "Durham"),
                                "location", Map.of("latitude", 35.9940, "longitude", -78.8986))))
                .when().post(t.path("/restaurants"))
                .then().statusCode(200).body("count", equalTo(3));
    }

    private static List<String> names(String ql) {
        return as(t.adminToken()).queryParam("ql", ql).queryParam("limit", 50)
                .when().get(t.path("/restaurants"))
                .then().statusCode(200).extract().path("entities.name");
    }

    @Test
    void operators() {
        assertThat(names("cuisine = 'thai'")).containsExactlyInAnyOrder("ThaiVilla", "ThaiExpress");
        assertThat(names("rating >= 4.8 and open = true")).containsExactlyInAnyOrder("ThaiVilla", "BellaNapoli");
        assertThat(names("not cuisine = 'thai'")).containsExactly("BellaNapoli");
        assertThat(names("address.city = 'raleigh'")).containsExactly("ThaiVilla");
        assertThat(names("tags = 'curry'")).containsExactly("ThaiVilla");
        assertThat(names("description contains 'noodles'")).containsExactly("ThaiVilla");
        assertThat(names("name contains 'thai*'")).containsExactlyInAnyOrder("ThaiVilla", "ThaiExpress");
        assertThat(names("location within 20000 of 35.78, -78.64")).containsExactlyInAnyOrder("ThaiVilla", "ThaiExpress");
        assertThat(names("select * order by rating desc")).containsExactly("BellaNapoli", "ThaiVilla", "ThaiExpress");
    }

    @Test
    void syntaxErrorIs400() {
        as(t.adminToken()).queryParam("ql", "select * where rating >=")
                .when().get(t.path("/restaurants"))
                .then().statusCode(400).body("error", equalTo("ql_syntax_error"));
    }

    @Test
    void asyncIndexingWithoutSync() {
        as(t.adminToken()).contentType(ContentType.JSON).body(Map.of("name", "LateComer", "cuisine", "korean"))
                .when().post(t.path("/restaurants")).then().statusCode(200);
        eventually(Duration.ofSeconds(15), () ->
                assertThat(names("cuisine = 'korean'")).containsExactly("LateComer"));

        as(t.adminToken()).contentType(ContentType.JSON).body(Map.of("cuisine", "fusion"))
                .when().put(t.path("/restaurants/latecomer")).then().statusCode(200);
        eventually(Duration.ofSeconds(15), () -> {
            assertThat(names("cuisine = 'korean'")).isEmpty();
            assertThat(names("cuisine = 'fusion'")).containsExactly("LateComer");
        });

        as(t.adminToken()).when().delete(t.path("/restaurants/latecomer")).then().statusCode(200);
        eventually(Duration.ofSeconds(15), () -> assertThat(names("cuisine = 'fusion'")).isEmpty());
    }

    @Test
    void cursorPagingOverQueries() {
        List<Map<String, Object>> scores = new ArrayList<>();
        for (int i = 0; i < 12; i++) {
            scores.add(Map.of("name", "s" + i, "score", i));
        }
        as(t.adminToken()).contentType(ContentType.JSON).queryParam("sync", true).body(scores)
                .when().post(t.path("/scores")).then().statusCode(200);

        Set<String> seen = new HashSet<>();
        List<Integer> order = new ArrayList<>();
        String cursor = null;
        int pages = 0;
        do {
            var req = as(t.adminToken()).queryParam("ql", "score >= 2 order by score desc").queryParam("limit", 4);
            if (cursor != null) {
                req = req.queryParam("cursor", cursor);
            }
            Response page = req.when().get(t.path("/scores")).then().statusCode(200).extract().response();
            seen.addAll(page.path("entities.uuid"));
            order.addAll(page.path("entities.score"));
            cursor = page.path("cursor");
            pages++;
        } while (cursor != null && pages < 10);
        assertThat(seen).hasSize(10);
        assertThat(order).isSortedAccordingTo((a, b) -> b - a);
    }

    @Test
    void queriesOverConnections() {
        String token = t.adminToken();
        as(token).contentType(ContentType.JSON).queryParam("sync", true)
                .body(List.of(Map.of("username", "dave"),
                        Map.of("username", "ana", "city", "Munich"),
                        Map.of("username", "bo", "city", "Berlin")))
                .when().post(t.path("/users")).then().statusCode(200);
        as(token).when().post(t.path("/users/dave/following/users/ana")).then().statusCode(200);
        as(token).when().post(t.path("/users/dave/following/users/bo")).then().statusCode(200);

        eventually(Duration.ofSeconds(15), () ->
                as(token).queryParam("ql", "city = 'Munich'")
                        .when().get(t.path("/users/dave/following"))
                        .then().statusCode(200)
                        .body("entities.username", contains("ana")));
        eventually(Duration.ofSeconds(15), () ->
                as(token).queryParam("ql", "select * order by username asc")
                        .when().get(t.path("/users/ana/connecting/following"))
                        .then().statusCode(200)
                        .body("entities.username", containsInAnyOrder("dave")));
    }
}
