package org.losergrid.api;

import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsInAnyOrder;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.hasKey;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.nullValue;

import com.datastax.oss.driver.api.core.cql.SimpleStatement;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.TestProfile;
import io.restassured.http.ContentType;
import io.restassured.response.Response;
import jakarta.inject.Inject;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.losergrid.api.config.CqlStorage;

@QuarkusTest
@TestProfile(CassandraTestProfile.class)
class Phase2GraphIT {

    @Inject
    CqlStorage storage;

    @Test
    void socialGraphConnectionsReverseLookupsPaginationAndCascadeCleanup() {
        given()
                .contentType(ContentType.JSON)
                .body(Map.of("organization", "GraphOrg"))
                .when().post("/management/organizations")
                .then()
                .statusCode(200);

        String appIdStr = given()
                .contentType(ContentType.JSON)
                .body(Map.of("name", "Social"))
                .when().post("/management/orgs/graphorg/apps")
                .then()
                .statusCode(200)
                .extract().path("data.application.uuid");
        UUID appId = UUID.fromString(appIdStr);

        String daveIdStr = given()
                .contentType(ContentType.JSON)
                .body(Map.of("username", "dave", "email", "dave@graph.dev"))
                .when().post("/graphorg/social/users")
                .then()
                .statusCode(200)
                .extract().path("entities[0].uuid");
        UUID daveId = UUID.fromString(daveIdStr);

        String alexId = given()
                .contentType(ContentType.JSON)
                .body(Map.of("username", "alex", "email", "alex@graph.dev"))
                .when().post("/graphorg/social/users")
                .then()
                .statusCode(200)
                .extract().path("entities[0].uuid");

        String samId = given()
                .contentType(ContentType.JSON)
                .body(Map.of("username", "sam", "email", "sam@graph.dev"))
                .when().post("/graphorg/social/users")
                .then()
                .statusCode(200)
                .extract().path("entities[0].uuid");

        List<String> followerIds = new ArrayList<>();
        for (int i = 0; i < 15; i++) {
            String fId = given()
                    .contentType(ContentType.JSON)
                    .body(Map.of("username", "f" + i, "email", "f" + i + "@graph.dev"))
                    .when().post("/graphorg/social/users")
                    .then()
                    .statusCode(200)
                    .extract().path("entities[0].uuid");
            followerIds.add(fId);
        }

        String p1Id = given()
                .contentType(ContentType.JSON)
                .body(Map.of("name", "p1", "text", "First post"))
                .when().post("/graphorg/social/posts")
                .then()
                .statusCode(200)
                .extract().path("entities[0].uuid");

        String p2Id = given()
                .contentType(ContentType.JSON)
                .body(Map.of("name", "p2", "text", "Second post"))
                .when().post("/graphorg/social/posts")
                .then()
                .statusCode(200)
                .extract().path("entities[0].uuid");

        // 2. Connect (including idempotent POST with empty body)
        given()
                .when().post("/graphorg/social/users/dave/following/users/alex")
                .then()
                .statusCode(200)
                .body("action", equalTo("post"))
                .body("path", equalTo("/users/" + daveIdStr + "/following/users/" + alexId))
                .body("count", equalTo(1))
                .body("entities[0].uuid", equalTo(alexId));

        given()
                .when().post("/graphorg/social/users/dave/following/users/alex")
                .then()
                .statusCode(200)
                .body("entities[0].uuid", equalTo(alexId));

        given()
                .when().post("/graphorg/social/users/dave/following/users/sam")
                .then()
                .statusCode(200);

        given()
                .when().post("/graphorg/social/users/dave/likes/posts/p1")
                .then()
                .statusCode(200);

        given()
                .when().post("/graphorg/social/users/dave/likes/posts/p2")
                .then()
                .statusCode(200);

        for (int i = 0; i < 15; i++) {
            given()
                    .when().post("/graphorg/social/users/f" + i + "/following/users/dave")
                    .then()
                    .statusCode(200);
        }

        // 3. Outgoing lookups
        given()
                .when().get("/graphorg/social/users/dave/following")
                .then()
                .statusCode(200)
                .body("action", equalTo("get"))
                .body("count", equalTo(2))
                .body("entities.uuid", containsInAnyOrder(alexId, samId));

        given()
                .when().get("/graphorg/social/users/dave/likes")
                .then()
                .statusCode(200)
                .body("count", equalTo(2))
                .body("entities.uuid", containsInAnyOrder(p1Id, p2Id))
                .body("entities.type", containsInAnyOrder("post", "post"));

        // 4. Reverse lookups
        given()
                .when().get("/graphorg/social/users/alex/connecting/following")
                .then()
                .statusCode(200)
                .body("count", equalTo(1))
                .body("entities[0].uuid", equalTo(daveIdStr));

        given()
                .when().get("/graphorg/social/posts/p1/connecting/likes")
                .then()
                .statusCode(200)
                .body("count", equalTo(1))
                .body("entities[0].uuid", equalTo(daveIdStr));

        // 4b. Connection metadata on single-entity GET, and verb removal after the last edge goes away
        given()
                .when().get("/graphorg/social/users/dave")
                .then()
                .statusCode(200)
                .body("entities[0].metadata.path", equalTo("/users/" + daveIdStr))
                .body("entities[0].metadata.connections.following",
                        equalTo("/users/" + daveIdStr + "/following"))
                .body("entities[0].metadata.connections.likes", equalTo("/users/" + daveIdStr + "/likes"))
                .body("entities[0].metadata.connecting.following",
                        equalTo("/users/" + daveIdStr + "/connecting/following"));
        given()
                .when().get("/graphorg/social/users/alex")
                .then()
                .statusCode(200)
                .body("entities[0].metadata.connecting.following",
                        equalTo("/users/" + alexId + "/connecting/following"))
                .body("entities[0].metadata", not(hasKey("connections")));
        given().when().post("/graphorg/social/users/dave/blocks/users/alex").then().statusCode(200);
        given().when().get("/graphorg/social/users/dave").then().statusCode(200)
                .body("entities[0].metadata.connections", hasKey("blocks"));
        given().when().get("/graphorg/social/users/alex").then().statusCode(200)
                .body("entities[0].metadata.connecting", hasKey("blocks"));
        given().when().delete("/graphorg/social/users/dave/blocks/users/alex").then().statusCode(200);
        given().when().get("/graphorg/social/users/dave").then().statusCode(200)
                .body("entities[0].metadata.connections", not(hasKey("blocks")))
                .body("entities[0].metadata.connections", hasKey("following"));
        given().when().get("/graphorg/social/users/alex").then().statusCode(200)
                .body("entities[0].metadata.connecting", not(hasKey("blocks")));
        given().when().get("/graphorg/social/posts/p2").then().statusCode(200)
                .body("entities[0].metadata.connections", nullValue());

        // 5. Cursor pagination on incoming connections
        List<String> pagedFollowers = new ArrayList<>();
        String cursor = null;
        do {
            var req = given().queryParam("limit", 4);
            if (cursor != null) {
                req = req.queryParam("cursor", cursor);
            }
            Response page = req.when().get("/graphorg/social/users/dave/connecting/following")
                    .then()
                    .statusCode(200)
                    .extract().response();

            List<String> pageIds = page.path("entities.uuid");
            assertThat(pageIds.size()).isLessThanOrEqualTo(4);
            pagedFollowers.addAll(pageIds);
            cursor = page.path("cursor");
        } while (cursor != null);

        Set<String> uniqueFollowers = new HashSet<>(pagedFollowers);
        assertThat(pagedFollowers).hasSize(15);
        assertThat(uniqueFollowers).containsExactlyInAnyOrderElementsOf(followerIds);

        // 6. Idempotent disconnect
        given()
                .when().delete("/graphorg/social/users/dave/following/users/sam")
                .then()
                .statusCode(200)
                .body("action", equalTo("delete"))
                .body("count", equalTo(1));

        given()
                .when().delete("/graphorg/social/users/dave/following/users/sam")
                .then()
                .statusCode(200)
                .body("action", equalTo("delete"))
                .body("count", equalTo(0));

        given()
                .when().get("/graphorg/social/users/dave/following")
                .then()
                .statusCode(200)
                .body("count", equalTo(1))
                .body("entities[0].uuid", equalTo(alexId));

        given()
                .when().get("/graphorg/social/users/sam/connecting/following")
                .then()
                .statusCode(200)
                .body("count", equalTo(0));

        // 7. Error cases: missing target -> 404, reserved verb -> 400
        given()
                .when().post("/graphorg/social/users/dave/following/users/nobody")
                .then()
                .statusCode(404)
                .body("error", equalTo("entity_not_found"));

        given()
                .when().post("/graphorg/social/users/dave/connecting/users/alex")
                .then()
                .statusCode(400)
                .body("error", equalTo("invalid_verb"));

        // 8. Delete entity -> cascade-clean incident edges asynchronously
        given()
                .when().delete("/graphorg/social/users/dave")
                .then()
                .statusCode(200);

        storage.awaitPendingCleanups();

        given()
                .when().get("/graphorg/social/users/alex/connecting/following")
                .then()
                .statusCode(200)
                .body("count", equalTo(0));

        given()
                .when().get("/graphorg/social/posts/p1/connecting/likes")
                .then()
                .statusCode(200)
                .body("count", equalTo(0));

        String ks = storage.keyspace();
        assertThat(storage.session().execute(SimpleStatement.newInstance(
                "SELECT * FROM " + ks + ".graph_edges_out WHERE app_id = ? AND src_entity_id = ? AND edge_type = ?",
                appId, daveId, "following")).all()).isEmpty();
        assertThat(storage.session().execute(SimpleStatement.newInstance(
                "SELECT * FROM " + ks + ".graph_edges_in WHERE app_id = ? AND dst_entity_id = ? AND edge_type = ?",
                appId, daveId, "following")).all()).isEmpty();
        assertThat(storage.session().execute(SimpleStatement.newInstance(
                "SELECT * FROM " + ks + ".graph_edges_lookup WHERE app_id = ? AND src_entity_id = ? AND edge_type = ?",
                appId, daveId, "likes")).all()).isEmpty();
        assertThat(storage.session().execute(SimpleStatement.newInstance(
                "SELECT * FROM " + ks + ".entity_edge_types WHERE app_id = ? AND entity_id = ?",
                appId, daveId)).all()).isEmpty();
    }
}
