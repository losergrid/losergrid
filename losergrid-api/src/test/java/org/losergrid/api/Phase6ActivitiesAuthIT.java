package org.losergrid.api;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.equalTo;
import static org.losergrid.api.TestAuth.as;

import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.TestProfile;
import io.restassured.http.ContentType;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Activity paths under RBAC. NATS is off in this profile, so the API fans out inline;
 * this also covers that fallback.
 */
@QuarkusTest
@TestProfile(AuthTestProfile.class)
class Phase6ActivitiesAuthIT {

    @Test
    void defaultRoleCanPostToOwnActivitiesAndReadOwnFeedOnly() {
        String su = TestAuth.superuserToken();
        as(su).contentType(ContentType.JSON)
                .body(Map.of("organization", "actauth", "username", "boss", "password", "boss-pass"))
                .when().post("/management/organizations").then().statusCode(200);
        as(su).contentType(ContentType.JSON).body(Map.of("name", "app"))
                .when().post("/management/orgs/actauth/apps").then().statusCode(200);

        for (String u : new String[] {"dave", "alex"}) {
            given().contentType(ContentType.JSON)
                    .body(Map.of("username", u, "password", u + "-pass"))
                    .when().post("/actauth/app/users").then().statusCode(200);
        }
        String dave = TestAuth.userToken("actauth", "app", "dave", "dave-pass");
        String alex = TestAuth.userToken("actauth", "app", "alex", "alex-pass");

        // alex follows dave (his own sub-path).
        as(alex).when().post("/actauth/app/users/alex/following/users/dave").then().statusCode(200);

        // dave posts to his own activities; alex may not post as dave.
        as(dave).contentType(ContentType.JSON).body(Map.of("verb", "post", "content", "hi"))
                .when().post("/actauth/app/users/dave/activities")
                .then().statusCode(200).body("entities[0].actor.username", equalTo("dave"));
        as(alex).contentType(ContentType.JSON).body(Map.of("verb", "post", "content", "forged"))
                .when().post("/actauth/app/users/dave/activities").then().statusCode(403);
        given().contentType(ContentType.JSON).body(Map.of("verb", "post"))
                .when().post("/actauth/app/users/dave/activities").then().statusCode(401);

        // Inline fan-out: alex's feed has dave's activity at once.
        as(alex).when().get("/actauth/app/users/alex/feed")
                .then().statusCode(200)
                .body("entities.size()", equalTo(1))
                .body("entities[0].content", equalTo("hi"));
        as(dave).when().get("/actauth/app/users/dave/activities")
                .then().statusCode(200).body("entities.size()", equalTo(1));

        // Groups are for admins: a default user cannot post to a group.
        as("" + TestAuth.adminToken("boss", "boss-pass")).contentType(ContentType.JSON)
                .body(Map.of("path", "crew")).when().post("/actauth/app/groups").then().statusCode(200);
        as(dave).contentType(ContentType.JSON).body(Map.of("verb", "post"))
                .when().post("/actauth/app/groups/crew/activities").then().statusCode(403);
    }
}
