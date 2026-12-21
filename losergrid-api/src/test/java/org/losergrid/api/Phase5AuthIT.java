package org.losergrid.api;

import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsInAnyOrder;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.hasKey;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.notNullValue;
import static org.losergrid.api.TestAuth.as;

import com.datastax.oss.driver.api.core.cql.Row;
import com.datastax.oss.driver.api.core.cql.SimpleStatement;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.TestProfile;
import io.restassured.http.ContentType;
import jakarta.inject.Inject;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.losergrid.api.config.CqlStorage;

@QuarkusTest
@TestProfile(AuthTestProfile.class)
class Phase5AuthIT {

    @Inject
    CqlStorage storage;

    @Test
    void oauthTokensAndPathBasedRbac() {
        // ---- 1. Superuser and management endpoints ------------------------------------------
        given().contentType(ContentType.JSON)
                .body(Map.of("grant_type", "password", "username", "superuser", "password", "wrong"))
                .when().post("/management/token")
                .then().statusCode(400).body("error", equalTo("invalid_grant"));

        given().contentType(ContentType.JSON)
                .body(Map.of("grant_type", "magic"))
                .when().post("/management/token")
                .then().statusCode(400).body("error", equalTo("unsupported_grant_type"));

        given().contentType(ContentType.JSON).body(Map.of("organization", "nope"))
                .when().post("/management/organizations")
                .then().statusCode(401).body("error", equalTo("unauthorized"));

        given().when().get("/status").then().statusCode(200);

        String su = TestAuth.superuserToken();

        as(su).contentType(ContentType.JSON)
                .body(Map.of("organization", "acme", "username", "Ada", "email", "ada@acme.test",
                        "password", "ada-pass"))
                .when().post("/management/organizations")
                .then().statusCode(200)
                .body("data.organization.name", equalTo("acme"))
                .body("data.owner.username", equalTo("ada"))
                .body("data.owner", not(hasKey("password")));

        as(su).contentType(ContentType.JSON)
                .body(Map.of("organization", "rival", "username", "eve", "password", "eve-pass"))
                .when().post("/management/organizations")
                .then().statusCode(200);

        String adminHash = storage.auth().findAdminUser("ada").orElseThrow().passwordHash();
        assertThat(adminHash).startsWith("$argon2id$v=19$");

        // Form-encoded password grant (RFC 6749 style) for the org admin.
        String ada = given().contentType(ContentType.URLENC)
                .formParam("grant_type", "password")
                .formParam("username", "ada")
                .formParam("password", "ada-pass")
                .when().post("/management/token")
                .then().statusCode(200)
                .body("token_type", equalTo("Bearer"))
                .body("expires_in", equalTo(3600))
                .body("refresh_token", notNullValue())
                .body("user.organizations", hasItem("acme"))
                .extract().path("access_token");
        assertTokenClaims(ada, "admin");

        as(ada).when().get("/management/users/me")
                .then().statusCode(200).body("data.user.username", equalTo("ada"));

        String appId = as(ada).contentType(ContentType.JSON).body(Map.of("name", "eats"))
                .when().post("/management/orgs/acme/apps")
                .then().statusCode(200)
                .extract().path("data.application.uuid");
        as(ada).contentType(ContentType.JSON).body(Map.of("name", "other"))
                .when().post("/management/orgs/acme/apps")
                .then().statusCode(200);

        String eve = TestAuth.adminToken("eve", "eve-pass");
        as(eve).when().get("/management/orgs/acme/apps").then().statusCode(403);
        as(eve).when().get("/acme/eats/restaurants").then().statusCode(403);
        as(eve).when().get("/management/organizations").then().statusCode(403);
        as(su).when().get("/management/organizations").then().statusCode(200)
                .body("data.organizations.name", hasItem("acme"));
        as(ada).when().post("/management/apps/" + appId + "/reindex").then().statusCode(400)
                .body("error", equalTo("search_disabled"));
        as(eve).when().post("/management/apps/" + appId + "/reindex").then().statusCode(403);

        // ---- 2. Built-in roles ---------------------------------------------------------------
        as(ada).queryParam("limit", 50).when().get("/acme/eats/roles")
                .then().statusCode(200)
                .body("entities.name", containsInAnyOrder("admin", "default", "guest"));
        as(ada).when().get("/acme/eats/roles/guest/permissions")
                .then().statusCode(200).body("data", containsInAnyOrder("post:/users"));
        as(ada).when().delete("/acme/eats/roles/guest")
                .then().statusCode(400).body("error", equalTo("builtin_role"));

        as(ada).contentType(ContentType.JSON).body(Map.of("name", "ThaiVilla", "cuisine", "thai"))
                .when().post("/acme/eats/restaurants").then().statusCode(200);

        // ---- 3. Guest role -------------------------------------------------------------------
        given().when().get("/acme/eats/restaurants")
                .then().statusCode(401).body("error", equalTo("unauthorized"))
                .header("WWW-Authenticate", "Bearer");
        given().contentType(ContentType.JSON).body(Map.of("name", "x"))
                .when().post("/acme/eats/restaurants").then().statusCode(401);

        String daveId = given().contentType(ContentType.JSON)
                .body(Map.of("username", "dave", "email", "dave@acme.test", "password", "dave-pass"))
                .when().post("/acme/eats/users")
                .then().statusCode(200)
                .body("entities[0].username", equalTo("dave"))
                .body("entities[0]", not(hasKey("password")))
                .extract().path("entities[0].uuid");
        String alexId = given().contentType(ContentType.JSON)
                .body(Map.of("username", "alex", "password", "alex-pass"))
                .when().post("/acme/eats/users")
                .then().statusCode(200)
                .extract().path("entities[0].uuid");

        Row stored = storage.session().execute(SimpleStatement.newInstance(
                "SELECT payload_json FROM losergrid_it.entities_by_id WHERE app_id = ? AND entity_id = ?",
                UUID.fromString(appId), UUID.fromString(daveId))).one();
        assertThat(stored.getString("payload_json")).doesNotContain("password").doesNotContain("dave-pass");
        assertThat(storage.auth().findUserPasswordHash(UUID.fromString(appId), UUID.fromString(daveId)))
                .get().asString().startsWith("$argon2id$");

        // ---- 4. App user tokens and the default role ---------------------------------------
        given().contentType(ContentType.JSON)
                .body(Map.of("grant_type", "password", "username", "dave", "password", "nope"))
                .when().post("/acme/eats/token")
                .then().statusCode(400).body("error", equalTo("invalid_grant"));
        given().contentType(ContentType.JSON)
                .body(Map.of("grant_type", "password", "username", "ghost", "password", "nope"))
                .when().post("/acme/eats/token")
                .then().statusCode(400).body("error", equalTo("invalid_grant"));

        Map<String, Object> daveLogin = given().contentType(ContentType.JSON)
                .body(Map.of("grant_type", "password", "username", "DAVE", "password", "dave-pass"))
                .when().post("/acme/eats/token")
                .then().statusCode(200)
                .body("user.uuid", equalTo(daveId))
                .body("user", not(hasKey("password")))
                .extract().as(Map.class);
        String dave = (String) daveLogin.get("access_token");
        assertTokenClaims(dave, "user");
        String alex = TestAuth.userToken("acme", "eats", "alex", "alex-pass");

        as(dave).when().get("/acme/eats/restaurants").then().statusCode(200).body("count", equalTo(1));
        as(dave).contentType(ContentType.JSON).body(Map.of("name", "Nope"))
                .when().post("/acme/eats/restaurants").then().statusCode(403).body("error", equalTo("forbidden"));
        as(dave).contentType(ContentType.JSON).body(Map.of("bio", "hi"))
                .when().put("/acme/eats/users/dave").then().statusCode(200).body("entities[0].bio", equalTo("hi"));
        as(dave).contentType(ContentType.JSON).body(Map.of("bio", "by uuid"))
                .when().put("/acme/eats/users/" + daveId).then().statusCode(200);
        as(dave).contentType(ContentType.JSON).body(Map.of("bio", "hacked"))
                .when().put("/acme/eats/users/alex").then().statusCode(403);
        as(dave).when().delete("/acme/eats/users/" + alexId).then().statusCode(403);
        as(dave).when().post("/acme/eats/users/dave/likes/restaurants/thaivilla").then().statusCode(200);
        as(dave).when().get("/acme/eats/users/dave/likes").then().statusCode(200).body("count", equalTo(1));
        as(alex).when().post("/acme/eats/users/dave/likes/restaurants/thaivilla").then().statusCode(403);

        // Users cannot grant themselves roles or permissions, even under /users/${user}/**.
        as(dave).when().post("/acme/eats/users/dave/roles/admin").then().statusCode(403);
        as(dave).contentType(ContentType.JSON).body(Map.of("permission", "*:/**"))
                .when().post("/acme/eats/users/dave/permissions").then().statusCode(403);
        as(dave).contentType(ContentType.JSON).body(Map.of("name", "root"))
                .when().post("/acme/eats/roles").then().statusCode(403);

        // Password change by the user, then login with the new password.
        as(dave).contentType(ContentType.JSON).body(Map.of("password", "dave-pass-2"))
                .when().put("/acme/eats/users/dave").then().statusCode(200)
                .body("entities[0]", not(hasKey("password")));
        // The change ended the old token; the new password gives a working one.
        as(dave).when().get("/acme/eats/restaurants").then().statusCode(401).body("error", equalTo("invalid_token"));
        dave = TestAuth.userToken("acme", "eats", "dave", "dave-pass-2");

        // A user token is valid only for its own app.
        as(dave).when().get("/acme/other/restaurants").then().statusCode(401)
                .body("error", equalTo("invalid_token"));
        as(dave).when().get("/management/orgs/acme/apps").then().statusCode(403);

        // ---- 5. Custom role, group-inherited roles, per-user overrides ------------------------
        as(ada).contentType(ContentType.JSON).body(Map.of("name", "Editor"))
                .when().post("/acme/eats/roles").then().statusCode(200);
        as(ada).contentType(ContentType.JSON).body(Map.of("permission", "post,put:/restaurants/**"))
                .when().post("/acme/eats/roles/editor/permissions")
                .then().statusCode(200).body("data", containsInAnyOrder("post,put:/restaurants/**"));
        as(ada).contentType(ContentType.JSON).body(Map.of("permission", "fly:/x"))
                .when().post("/acme/eats/roles/editor/permissions")
                .then().statusCode(400).body("error", equalTo("invalid_permission"));
        as(ada).contentType(ContentType.JSON).body(Map.of("path", "staff"))
                .when().post("/acme/eats/groups").then().statusCode(200);
        as(ada).when().post("/acme/eats/groups/staff/roles/editor").then().statusCode(200);
        as(ada).when().post("/acme/eats/groups/staff/users/dave").then().statusCode(200);

        as(dave).contentType(ContentType.JSON).body(Map.of("name", "Pho99"))
                .when().post("/acme/eats/restaurants").then().statusCode(200);
        as(ada).when().get("/acme/eats/users/dave/groups").then().statusCode(200)
                .body("entities.path", containsInAnyOrder("staff"));
        as(ada).when().get("/acme/eats/roles/editor/groups").then().statusCode(200)
                .body("entities.path", containsInAnyOrder("staff"));

        as(ada).when().delete("/acme/eats/groups/staff/users/dave").then().statusCode(200);
        as(dave).contentType(ContentType.JSON).body(Map.of("name", "Pho100"))
                .when().post("/acme/eats/restaurants").then().statusCode(403);

        as(ada).when().post("/acme/eats/users/alex/roles/editor").then().statusCode(200);
        as(ada).when().get("/acme/eats/users/alex/roles").then().statusCode(200)
                .body("entities.name", containsInAnyOrder("editor"));
        as(alex).contentType(ContentType.JSON).body(Map.of("rating", 5))
                .when().put("/acme/eats/restaurants/pho99").then().statusCode(200);
        as(alex).when().delete("/acme/eats/restaurants/pho99").then().statusCode(403);
        as(ada).contentType(ContentType.JSON).body(Map.of("permission", "delete:/restaurants/*"))
                .when().post("/acme/eats/users/alex/permissions").then().statusCode(200);
        as(alex).when().delete("/acme/eats/restaurants/pho99").then().statusCode(200);
        as(ada).queryParam("permission", "delete:/restaurants/*")
                .when().delete("/acme/eats/users/alex/permissions")
                .then().statusCode(200).body("data.size()", equalTo(0));

        // Deleting a custom role removes its grants.
        as(ada).when().delete("/acme/eats/roles/editor").then().statusCode(200);
        as(alex).contentType(ContentType.JSON).body(Map.of("rating", 1))
                .when().put("/acme/eats/restaurants/thaivilla").then().statusCode(403);

        // An app user holding the admin role may manage RBAC.
        as(ada).when().post("/acme/eats/users/alex/roles/admin").then().statusCode(200);
        as(alex).contentType(ContentType.JSON).body(Map.of("permission", "get:/reports/*"))
                .when().post("/acme/eats/roles/default/permissions").then().statusCode(200);

        // ---- 6. Client credentials -----------------------------------------------------------
        Map<String, String> appCreds = as(ada).when().post("/management/orgs/acme/apps/eats/credentials")
                .then().statusCode(200).extract().path("data.credentials");
        String basic = Base64.getEncoder().encodeToString(
                (appCreds.get("client_id") + ":" + appCreds.get("client_secret")).getBytes(StandardCharsets.UTF_8));
        String appClient = given().header("Authorization", "Basic " + basic)
                .contentType(ContentType.URLENC).formParam("grant_type", "client_credentials")
                .when().post("/acme/eats/token")
                .then().statusCode(200)
                .body("refresh_token", equalTo(null))
                .extract().path("access_token");
        assertTokenClaims(appClient, "client");
        as(appClient).contentType(ContentType.JSON).body(Map.of("name", "ClientMade"))
                .when().post("/acme/eats/restaurants").then().statusCode(200);
        as(appClient).when().get("/acme/other/restaurants").then().statusCode(403);
        as(appClient).when().get("/management/orgs/acme/apps").then().statusCode(403);
        given().contentType(ContentType.JSON)
                .body(Map.of("grant_type", "client_credentials",
                        "client_id", appCreds.get("client_id"), "client_secret", appCreds.get("client_secret")))
                .when().post("/management/token")
                .then().statusCode(401).body("error", equalTo("invalid_client"));
        given().contentType(ContentType.JSON)
                .body(Map.of("grant_type", "client_credentials",
                        "client_id", appCreds.get("client_id"), "client_secret", "wrong"))
                .when().post("/acme/eats/token")
                .then().statusCode(401).body("error", equalTo("invalid_client"));
        as(ada).when().get("/management/orgs/acme/apps/eats/credentials").then().statusCode(200)
                .body("data.credentials.client_id", equalTo(appCreds.get("client_id")))
                .body("data.credentials", not(hasKey("client_secret")));

        Map<String, String> orgCreds = as(ada).when().post("/management/orgs/acme/credentials")
                .then().statusCode(200).extract().path("data.credentials");
        String orgClient = given().contentType(ContentType.JSON)
                .body(Map.of("grant_type", "client_credentials",
                        "client_id", orgCreds.get("client_id"), "client_secret", orgCreds.get("client_secret")))
                .when().post("/management/token")
                .then().statusCode(200).extract().path("access_token");
        as(orgClient).contentType(ContentType.JSON).body(Map.of("name", "third"))
                .when().post("/management/orgs/acme/apps").then().statusCode(200);
        as(orgClient).when().get("/acme/other/restaurants").then().statusCode(200);
        as(orgClient).when().get("/management/orgs/rival/apps").then().statusCode(403);

        // ---- 7. Refresh, revocation and tampering --------------------------------------------
        // dave's first refresh token predates his password change, so it is dead.
        given().contentType(ContentType.JSON)
                .body(Map.of("grant_type", "refresh_token", "refresh_token", daveLogin.get("refresh_token")))
                .when().post("/acme/eats/token")
                .then().statusCode(400).body("error", equalTo("invalid_grant"));
        String refresh = given().contentType(ContentType.JSON)
                .body(Map.of("grant_type", "password", "username", "dave", "password", "dave-pass-2"))
                .when().post("/acme/eats/token")
                .then().statusCode(200).extract().path("refresh_token");
        String daveRefreshed = given().contentType(ContentType.JSON)
                .body(Map.of("grant_type", "refresh_token", "refresh_token", refresh))
                .when().post("/acme/eats/token")
                .then().statusCode(200).body("refresh_token", not(equalTo(refresh)))
                .extract().path("access_token");
        given().contentType(ContentType.JSON)
                .body(Map.of("grant_type", "refresh_token", "refresh_token", refresh))
                .when().post("/acme/eats/token")
                .then().statusCode(400).body("error", equalTo("invalid_grant"));

        as(daveRefreshed).when().get("/acme/eats/restaurants").then().statusCode(200);
        given().contentType(ContentType.JSON).body(Map.of("token", daveRefreshed))
                .when().post("/acme/eats/token/revoke").then().statusCode(200);
        as(daveRefreshed).when().get("/acme/eats/restaurants")
                .then().statusCode(401).body("error", equalTo("invalid_token"));

        String[] parts = alex.split("\\.");
        String forgedPayload = Base64.getUrlEncoder().withoutPadding().encodeToString(
                new String(Base64.getUrlDecoder().decode(parts[1]), StandardCharsets.UTF_8)
                        .replace("\"type\":\"user\"", "\"type\":\"admin\"").getBytes(StandardCharsets.UTF_8));
        as(parts[0] + "." + forgedPayload + "." + parts[2]).when().get("/acme/eats/restaurants")
                .then().statusCode(401).body("error", equalTo("invalid_token"));
        String noneHeader = Base64.getUrlEncoder().withoutPadding()
                .encodeToString("{\"alg\":\"none\"}".getBytes(StandardCharsets.UTF_8));
        as(noneHeader + "." + parts[1] + ".").when().get("/acme/eats/restaurants")
                .then().statusCode(401);
        given().queryParam("access_token", alex).when().get("/acme/eats/restaurants").then().statusCode(200);

        // ---- 8. Deleting a user removes credentials and memberships --------------------------
        as(ada).when().delete("/acme/eats/users/alex").then().statusCode(200);
        assertThat(storage.auth().findUserPasswordHash(UUID.fromString(appId), UUID.fromString(alexId))).isEmpty();
        assertThat(storage.rbac().listRoleUsers(UUID.fromString(appId), "admin")).isEmpty();
    }

    private static void assertTokenClaims(String jwt, String expectedType) {
        String[] parts = jwt.split("\\.");
        assertThat(parts).hasSize(3);
        String header = new String(Base64.getUrlDecoder().decode(parts[0]), StandardCharsets.UTF_8);
        String payload = new String(Base64.getUrlDecoder().decode(parts[1]), StandardCharsets.UTF_8);
        assertThat(header).contains("\"alg\":\"EdDSA\"");
        assertThat(payload).contains("\"type\":\"" + expectedType + "\"", "\"sub\":", "\"exp\":", "\"jti\":");
    }
}
