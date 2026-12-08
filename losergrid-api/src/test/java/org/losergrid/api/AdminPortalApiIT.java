package org.losergrid.api;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.greaterThan;
import static org.hamcrest.Matchers.hasKey;
import static org.hamcrest.Matchers.not;
import static org.losergrid.api.TestAuth.as;

import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.TestProfile;
import io.restassured.http.ContentType;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** API additions for the Admin Portal: application metadata and admin password change. */
@QuarkusTest
@TestProfile(AuthTestProfile.class)
class AdminPortalApiIT {

    @Test
    void applicationMetadataListsCollectionsWithCounts() {
        String su = TestAuth.superuserToken();
        as(su).contentType(ContentType.JSON)
                .body(Map.of("organization", "meta", "username", "mia", "password", "mia-pass"))
                .when().post("/management/organizations").then().statusCode(200);
        as(su).contentType(ContentType.JSON)
                .body(Map.of("organization", "metarival", "username", "rex", "password", "rex-pass"))
                .when().post("/management/organizations").then().statusCode(200);
        String mia = TestAuth.adminToken("mia", "mia-pass");
        String rex = TestAuth.adminToken("rex", "rex-pass");
        String appId = as(mia).contentType(ContentType.JSON).body(Map.of("name", "shop"))
                .when().post("/management/orgs/meta/apps").then().statusCode(200)
                .extract().path("data.application.uuid");

        for (String name : new String[] {"A", "B", "C"}) {
            as(mia).contentType(ContentType.JSON).body(Map.of("name", name))
                    .when().post("/meta/shop/restaurants").then().statusCode(200);
        }
        as(mia).contentType(ContentType.JSON).body(Map.of("username", "ula", "password", "ula-pass"))
                .when().post("/meta/shop/users").then().statusCode(200);

        // Guests: 401.
        given().when().get("/meta/shop").then().statusCode(401).body("error", equalTo("unauthorized"));

        // Org admin: full shape.
        as(mia).when().get("/meta/shop").then().statusCode(200)
                .body("action", equalTo("get"))
                .body("application", equalTo(appId))
                .body("path", equalTo("/"))
                .body("count", equalTo(1))
                .body("timestamp", greaterThan(0L))
                .body("entities[0].uuid", equalTo(appId))
                .body("entities[0].type", equalTo("application"))
                .body("entities[0].name", equalTo("meta/shop"))
                .body("entities[0].created", greaterThan(0L))
                .body("entities[0].metadata.collections.restaurants.name", equalTo("restaurants"))
                .body("entities[0].metadata.collections.restaurants.title", equalTo("Restaurants"))
                .body("entities[0].metadata.collections.restaurants.type", equalTo("restaurant"))
                .body("entities[0].metadata.collections.restaurants.count", equalTo(3))
                .body("entities[0].metadata.collections.restaurants", not(hasKey("countCapped")))
                .body("entities[0].metadata.collections.users.count", equalTo(1))
                .body("entities[0].metadata.collections.users.type", equalTo("user"));

        // Trailing slash and the sysadmin also work.
        as(su).when().get("/meta/shop/").then().statusCode(200).body("entities[0].name", equalTo("meta/shop"));

        // An admin of another org: 403. Unknown app: 404.
        as(rex).when().get("/meta/shop").then().statusCode(403);
        as(mia).when().get("/meta/nope").then().statusCode(404).body("error", equalTo("application_not_found"));

        // Org client and app client: 200.
        Map<String, String> orgCreds = as(mia).when().post("/management/orgs/meta/credentials")
                .then().statusCode(200).extract().path("data.credentials");
        String orgClient = given().contentType(ContentType.JSON)
                .body(Map.of("grant_type", "client_credentials",
                        "client_id", orgCreds.get("client_id"), "client_secret", orgCreds.get("client_secret")))
                .when().post("/management/token").then().statusCode(200).extract().path("access_token");
        as(orgClient).when().get("/meta/shop").then().statusCode(200);

        Map<String, String> appCreds = as(mia).when().post("/management/orgs/meta/apps/shop/credentials")
                .then().statusCode(200).extract().path("data.credentials");
        String appClient = given().contentType(ContentType.JSON)
                .body(Map.of("grant_type", "client_credentials",
                        "client_id", appCreds.get("client_id"), "client_secret", appCreds.get("client_secret")))
                .when().post("/meta/shop/token").then().statusCode(200).extract().path("access_token");
        as(appClient).when().get("/meta/shop").then().statusCode(200);

        // App user with the default role (get:/**): 200.
        String ula = TestAuth.userToken("meta", "shop", "ula", "ula-pass");
        as(ula).when().get("/meta/shop").then().statusCode(200)
                .body("entities[0].metadata.collections.restaurants.count", equalTo(3));

        // The new route does not shadow the collection and token routes.
        as(mia).when().get("/meta/shop/restaurants").then().statusCode(200).body("count", equalTo(3));
        given().contentType(ContentType.JSON)
                .body(Map.of("grant_type", "password", "username", "ula", "password", "ula-pass"))
                .when().post("/meta/shop/token").then().statusCode(200);
    }

    @Test
    void adminChangesOwnPassword() {
        String su = TestAuth.superuserToken();
        as(su).contentType(ContentType.JSON)
                .body(Map.of("organization", "pworg", "username", "pat", "password", "pat-old"))
                .when().post("/management/organizations").then().statusCode(200);
        as(su).contentType(ContentType.JSON)
                .body(Map.of("organization", "pwother", "username", "quinn", "password", "quinn-pw"))
                .when().post("/management/organizations").then().statusCode(200);
        String pat = TestAuth.adminToken("pat", "pat-old");
        String quinn = TestAuth.adminToken("quinn", "quinn-pw");

        // Anonymous: 401.
        given().contentType(ContentType.JSON).body(Map.of("oldpassword", "pat-old", "newpassword", "x"))
                .when().put("/management/users/pat/password").then().statusCode(401);

        // Another admin: 403, and the password is unchanged.
        as(quinn).contentType(ContentType.JSON).body(Map.of("oldpassword", "pat-old", "newpassword", "hijack"))
                .when().put("/management/users/pat/password").then().statusCode(403);

        // Wrong or missing old password: 400 invalid_grant.
        as(pat).contentType(ContentType.JSON).body(Map.of("oldpassword", "wrong", "newpassword", "pat-new"))
                .when().put("/management/users/pat/password").then().statusCode(400)
                .body("error", equalTo("invalid_grant"));
        as(pat).contentType(ContentType.JSON).body(Map.of("newpassword", "pat-new"))
                .when().put("/management/users/pat/password").then().statusCode(400)
                .body("error", equalTo("invalid_grant"));

        // Missing new password: 400.
        as(pat).contentType(ContentType.JSON).body(Map.of("oldpassword", "pat-old"))
                .when().put("/management/users/pat/password").then().statusCode(400)
                .body("error", equalTo("invalid_request"));

        // Success (username match is case-insensitive).
        as(pat).contentType(ContentType.JSON).body(Map.of("oldpassword", "pat-old", "newpassword", "pat-new"))
                .when().put("/management/users/PAT/password").then().statusCode(200)
                .body("action", equalTo("put"))
                .body("data.username", equalTo("pat"));

        given().contentType(ContentType.JSON)
                .body(Map.of("grant_type", "password", "username", "pat", "password", "pat-old"))
                .when().post("/management/token").then().statusCode(400).body("error", equalTo("invalid_grant"));
        TestAuth.adminToken("pat", "pat-new");
    }

    @Test
    void sysadminChangesAnyPasswordWithoutOldPassword() {
        String su = TestAuth.superuserToken();
        as(su).contentType(ContentType.JSON)
                .body(Map.of("organization", "pwsys", "username", "sam", "password", "sam-old"))
                .when().post("/management/organizations").then().statusCode(200);

        as(su).contentType(ContentType.JSON).body(Map.of("newpassword", "sam-new"))
                .when().put("/management/users/sam/password").then().statusCode(200);
        TestAuth.adminToken("sam", "sam-new");
        given().contentType(ContentType.JSON)
                .body(Map.of("grant_type", "password", "username", "sam", "password", "sam-old"))
                .when().post("/management/token").then().statusCode(400);

        as(su).contentType(ContentType.JSON).body(Map.of("newpassword", "x"))
                .when().put("/management/users/ghost/password").then().statusCode(404)
                .body("error", equalTo("user_not_found"));
    }
}
