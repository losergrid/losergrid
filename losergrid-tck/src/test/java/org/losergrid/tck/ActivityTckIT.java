package org.losergrid.tck;

import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.notNullValue;

import io.restassured.http.ContentType;
import java.time.Duration;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** Usergrid activities and feeds: posting, own activities, follower feeds (eventually), groups. */
class ActivityTckIT extends TckSupport {

    @Test
    void activitiesAndFeeds() {
        Tenant t = newTenant("activity");
        String token = t.adminToken();
        for (String u : new String[] {"dave", "alex", "sam"}) {
            as(token).contentType(ContentType.JSON).body(Map.of("username", u, "name", u.toUpperCase()))
                    .when().post(t.path("/users")).then().statusCode(200);
        }
        as(token).when().post(t.path("/users/alex/following/users/dave")).then().statusCode(200);

        // Usergrid activity shape: verb, content, actor defaulted from the user, published.
        as(token).contentType(ContentType.JSON)
                .body(Map.of("verb", "post", "content", "Hello from Dave", "title", "Greeting"))
                .when().post(t.path("/users/dave/activities"))
                .then().statusCode(200)
                .body("action", equalTo("post"))
                .body("entities[0].type", equalTo("activity"))
                .body("entities[0].verb", equalTo("post"))
                .body("entities[0].actor.displayName", equalTo("DAVE"))
                .body("entities[0].actor.username", equalTo("dave"))
                .body("entities[0].published", notNullValue());
        as(token).contentType(ContentType.JSON).body(Map.of("verb", "like", "content", "Second"))
                .when().post(t.path("/users/dave/activities")).then().statusCode(200);
        as(token).contentType(ContentType.JSON).body(Map.of("content", "no verb"))
                .when().post(t.path("/users/dave/activities")).then().statusCode(400);

        // Own activities and feed are immediate, newest first; the activity is a normal entity.
        as(token).when().get(t.path("/users/dave/activities")).then().statusCode(200)
                .body("count", equalTo(2))
                .body("entities[0].content", equalTo("Second"))
                .body("entities[1].content", equalTo("Hello from Dave"));
        as(token).when().get(t.path("/users/dave/feed")).then().statusCode(200).body("count", equalTo(2));
        as(token).when().get(t.path("/activities")).then().statusCode(200).body("count", equalTo(2));

        // Followers see activities eventually; non-followers never do.
        eventually(Duration.ofSeconds(15), () ->
                as(token).when().get(t.path("/users/alex/feed")).then().statusCode(200)
                        .body("count", equalTo(2))
                        .body("entities[0].content", equalTo("Second")));
        as(token).when().get(t.path("/users/sam/feed")).then().statusCode(200).body("count", equalTo(0));

        // Cursor paging.
        String cursor = as(token).queryParam("limit", 1).when().get(t.path("/users/alex/feed"))
                .then().statusCode(200)
                .body("count", equalTo(1))
                .body("entities[0].content", equalTo("Second"))
                .extract().path("cursor");
        as(token).queryParam("limit", 1).queryParam("cursor", cursor)
                .when().get(t.path("/users/alex/feed")).then().statusCode(200)
                .body("entities[0].content", equalTo("Hello from Dave"));

        // Groups: activities fan out to members; the group feed is the group's own activities.
        as(token).contentType(ContentType.JSON).body(Map.of("path", "crew", "title", "The Crew"))
                .when().post(t.path("/groups")).then().statusCode(200);
        as(token).when().post(t.path("/groups/crew/users/sam")).then().statusCode(200);
        as(token).contentType(ContentType.JSON).body(Map.of("verb", "post", "content", "crew news"))
                .when().post(t.path("/groups/crew/activities")).then().statusCode(200);
        as(token).when().get(t.path("/groups/crew/activities")).then().statusCode(200).body("count", equalTo(1));
        as(token).when().get(t.path("/groups/crew/feed")).then().statusCode(200)
                .body("entities[0].content", equalTo("crew news"));
        eventually(Duration.ofSeconds(15), () ->
                as(token).when().get(t.path("/users/sam/feed")).then().statusCode(200)
                        .body("count", equalTo(1)));

        // Fan-out delivery is visible in the low-cardinality metrics (no ids in tags).
        String metrics = anonymous().when().get("/q/metrics").then().statusCode(200).extract().asString();
        org.assertj.core.api.Assertions.assertThat(metrics)
                .contains("losergrid_activity_fanout_delivered_total")
                .contains("losergrid_activity_fanout_pending");
    }
}
