package org.losergrid.tck;

import static org.hamcrest.Matchers.containsInAnyOrder;
import static org.hamcrest.Matchers.equalTo;

import io.restassured.http.ContentType;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** Directed graph connections, reverse traversal and cascade cleanup. */
class GraphTckIT extends TckSupport {

    @Test
    void socialGraph() {
        Tenant t = newTenant("graph");
        String token = t.adminToken();
        as(token).contentType(ContentType.JSON)
                .body(List.of(Map.of("username", "dave"), Map.of("username", "alex"), Map.of("username", "sam")))
                .when().post(t.path("/users")).then().statusCode(200).body("count", equalTo(3));
        as(token).contentType(ContentType.JSON).body(Map.of("name", "p1", "title", "Hello"))
                .when().post(t.path("/posts")).then().statusCode(200);

        as(token).when().post(t.path("/users/dave/following/users/alex")).then().statusCode(200)
                .body("entities[0].username", equalTo("alex"));
        String daveUuid = as(token).when().get(t.path("/users/dave")).then().extract().path("entities[0].uuid");
        String alexUuid = as(token).when().get(t.path("/users/alex")).then().extract().path("entities[0].uuid");
        as(token).when().post(t.path("/users/dave/following/users/alex")).then().statusCode(200);
        as(token).when().post(t.path("/users/sam/following/users/alex")).then().statusCode(200);
        as(token).when().post(t.path("/users/dave/likes/posts/p1")).then().statusCode(200);
        as(token).when().post(t.path("/users/dave/likes/posts/missing")).then().statusCode(404);

        as(token).when().get(t.path("/users/dave/following")).then().statusCode(200)
                .body("count", equalTo(1))
                .body("entities.username", containsInAnyOrder("alex"));
        as(token).when().get(t.path("/users/alex/connecting/following")).then().statusCode(200)
                .body("entities.username", containsInAnyOrder("dave", "sam"));
        as(token).when().get(t.path("/posts/p1/connecting/likes")).then().statusCode(200)
                .body("entities.username", containsInAnyOrder("dave"));

        as(token).when().get(t.path("/users/dave")).then().statusCode(200)
                .body("entities[0].metadata.connections.following", equalTo("/users/" + daveUuid + "/following"))
                .body("entities[0].metadata.connections.likes", equalTo("/users/" + daveUuid + "/likes"));
        as(token).when().get(t.path("/users/alex")).then().statusCode(200)
                .body("entities[0].metadata.connecting.following",
                        equalTo("/users/" + alexUuid + "/connecting/following"));

        as(token).when().delete(t.path("/users/sam/following/users/alex")).then().statusCode(200);
        as(token).when().get(t.path("/users/alex/connecting/following")).then().statusCode(200)
                .body("entities.username", containsInAnyOrder("dave"));

        // Deleting an entity removes its edges asynchronously.
        as(token).when().delete(t.path("/users/dave")).then().statusCode(200);
        eventually(Duration.ofSeconds(10), () -> {
            as(token).when().get(t.path("/users/alex/connecting/following")).then().statusCode(200)
                    .body("count", equalTo(0));
            as(token).when().get(t.path("/posts/p1/connecting/likes")).then().statusCode(200)
                    .body("count", equalTo(0));
        });
    }
}
