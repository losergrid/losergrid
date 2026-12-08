package org.losergrid.api;

import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.notNullValue;

import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.TestProfile;
import io.restassured.http.ContentType;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;

/** Activities and feeds with the NATS fan-out consumer running (Cassandra, Solr, NATS). */
@QuarkusTest
@TestProfile(FullStackTestProfile.class)
class Phase6ActivitiesIT {

    private static final String BASE = "/actorg/stream";

    @Test
    void postListFeedAndFanOutThroughNats() throws Exception {
        given().contentType(ContentType.JSON).body(Map.of("organization", "ActOrg"))
                .when().post("/management/organizations").then().statusCode(200);
        given().contentType(ContentType.JSON).body(Map.of("name", "Stream"))
                .when().post("/management/orgs/actorg/apps").then().statusCode(200);

        String aliceId = createUser("alice", "Alice Anderson");
        String bobId = createUser("bob", null);
        createUser("carol", null);

        // bob follows alice; carol follows nobody.
        given().when().post(BASE + "/users/bob/following/users/alice").then().statusCode(200);

        // ---- Post: defaults for actor and published, linked entity in the activities collection.
        String first = given().contentType(ContentType.JSON)
                .body(Map.of("verb", "post", "content", "hello world", "title", "First"))
                .when().post(BASE + "/users/alice/activities")
                .then().statusCode(200)
                .body("action", equalTo("post"))
                .body("path", equalTo("/users/" + aliceId + "/activities"))
                .body("entities[0].type", equalTo("activity"))
                .body("entities[0].verb", equalTo("post"))
                .body("entities[0].content", equalTo("hello world"))
                .body("entities[0].actor.username", equalTo("alice"))
                .body("entities[0].actor.displayName", equalTo("Alice Anderson"))
                .body("entities[0].actor.uuid", equalTo(aliceId))
                .body("entities[0].published", notNullValue())
                .extract().path("entities[0].uuid");

        // A client-supplied actor and published time are kept.
        given().contentType(ContentType.JSON)
                .body(Map.of("verb", "like", "published", 1234L,
                        "actor", Map.of("displayName", "Custom", "objectType", "person")))
                .when().post(BASE + "/users/alice/activities")
                .then().statusCode(200)
                .body("entities[0].actor.displayName", equalTo("Custom"))
                .body("entities[0].published", equalTo(1234));

        given().contentType(ContentType.JSON).body(Map.of("content", "no verb"))
                .when().post(BASE + "/users/alice/activities")
                .then().statusCode(400).body("error", equalTo("invalid_request"));
        given().contentType(ContentType.JSON).body(Map.of("verb", "post"))
                .when().post(BASE + "/users/ghost/activities")
                .then().statusCode(404);

        // ---- It is a normal entity: addressable, listed in /activities.
        given().when().get(BASE + "/activities/" + first)
                .then().statusCode(200).body("entities[0].content", equalTo("hello world"));
        given().when().get(BASE + "/activities")
                .then().statusCode(200).body("entities.size()", equalTo(2));

        // Own activities are immediately visible, newest first, in the author's feed too.
        given().when().get(BASE + "/users/alice/activities")
                .then().statusCode(200)
                .body("entities.size()", equalTo(2))
                .body("entities[0].verb", equalTo("like"))
                .body("entities[1].uuid", equalTo(first));
        given().when().get(BASE + "/users/alice/feed")
                .then().statusCode(200).body("entities.size()", equalTo(2));

        // ---- Fan-out is asynchronous: the follower sees the activities eventually; others never.
        eventually("bob's feed has alice's two activities",
                () -> feedSize("bob") == 2);
        assertThat(feedSize("carol")).isZero();
        given().when().get(BASE + "/users/bob/activities")
                .then().statusCode(200).body("entities.size()", equalTo(0));
        given().when().get(BASE + "/users/bob/feed")
                .then().statusCode(200)
                .body("entities[0].verb", equalTo("like"))
                .body("entities[1].uuid", equalTo(first));

        // ---- Paging, newest first, no duplicates.
        for (int i = 1; i <= 4; i++) {
            given().contentType(ContentType.JSON).body(Map.of("verb", "post", "content", "n" + i))
                    .when().post(BASE + "/users/alice/activities").then().statusCode(200);
        }
        eventually("bob's feed has six activities", () -> feedSize("bob") == 6);
        List<String> seen = new java.util.ArrayList<>();
        String cursor = null;
        int pages = 0;
        do {
            var req = given().queryParam("limit", 4);
            if (cursor != null) {
                req = req.queryParam("cursor", cursor);
            }
            var resp = req.when().get(BASE + "/users/bob/feed").then().statusCode(200).extract();
            seen.addAll(resp.path("entities.uuid"));
            cursor = resp.path("cursor");
            pages++;
        } while (cursor != null && pages < 5);
        assertThat(pages).isEqualTo(2);
        assertThat(seen).hasSize(6).doesNotHaveDuplicates();
        assertThat(seen.getLast()).isEqualTo(first);

        // ---- ql ordering on the activities collection and on a user's activities.
        eventually("ql order by created desc finds the newest activity first", () -> {
            var found = given().queryParam("ql", "order by created desc").queryParam("limit", 1)
                    .when().get(BASE + "/activities").then().extract();
            return found.statusCode() == 200
                    && "n4".equals(found.path("entities[0].content"));
        });
        eventually("ql on a user's activities", () -> {
            var found = given().queryParam("ql", "select * where verb = 'like'")
                    .when().get(BASE + "/users/alice/activities").then().extract();
            return found.statusCode() == 200 && found.<List<?>>path("entities").size() == 1;
        });

        // ---- Groups: posts fan out to members' feeds; the group feed is its own activities.
        given().contentType(ContentType.JSON).body(Map.of("path", "devs", "title", "Developers"))
                .when().post(BASE + "/groups").then().statusCode(200);
        given().when().post(BASE + "/groups/devs/users/carol").then().statusCode(200);
        given().contentType(ContentType.JSON)
                .body(Map.of("verb", "post", "content", "standup at 9"))
                .when().post(BASE + "/groups/devs/activities")
                .then().statusCode(200)
                .body("entities[0].actor.objectType", equalTo("group"))
                .body("entities[0].actor.displayName", equalTo("Developers"));
        given().when().get(BASE + "/groups/devs/activities")
                .then().statusCode(200).body("entities.size()", equalTo(1));
        given().when().get(BASE + "/groups/devs/feed")
                .then().statusCode(200)
                .body("entities.size()", equalTo(1))
                .body("entities[0].content", equalTo("standup at 9"));
        eventually("group member's feed has the group activity", () -> feedSize("carol") == 1);
        assertThat(feedSize("bob")).isEqualTo(6);

        // ---- Delete: the user's own index rows go; rows in others' feeds dangle but are skipped.
        given().when().delete(BASE + "/users/alice").then().statusCode(200);
        given().when().get(BASE + "/users/alice/feed").then().statusCode(404);
        given().when().delete(BASE + "/activities/" + first).then().statusCode(200);
        assertThat(feedSize("bob")).isEqualTo(5);
        assertThat(bobId).isNotBlank();
    }

    private String createUser(String username, String name) {
        Map<String, Object> body = new java.util.LinkedHashMap<>();
        body.put("username", username);
        body.put("email", username + "@act.dev");
        if (name != null) {
            body.put("name", name);
        }
        return given().contentType(ContentType.JSON).body(body)
                .when().post(BASE + "/users").then().statusCode(200).extract().path("entities[0].uuid");
    }

    private int feedSize(String user) {
        return given().queryParam("limit", 100).when().get(BASE + "/users/" + user + "/feed")
                .then().statusCode(200).extract().<List<?>>path("entities").size();
    }

    private static void eventually(String what, Supplier<Boolean> condition) throws InterruptedException {
        long deadline = System.currentTimeMillis() + 15_000;
        while (System.currentTimeMillis() < deadline) {
            if (condition.get()) {
                return;
            }
            Thread.sleep(150);
        }
        throw new AssertionError("Timed out waiting for: " + what);
    }
}
