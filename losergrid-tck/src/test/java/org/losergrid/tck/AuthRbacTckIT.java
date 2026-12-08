package org.losergrid.tck;

import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.hasItems;
import static org.hamcrest.Matchers.hasKey;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.notNullValue;

import io.restassured.http.ContentType;
import java.util.Map;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** OAuth 2.0 tokens and path-based RBAC: guest, default and custom roles, and clients. */
class AuthRbacTckIT extends TckSupport {

    private static Tenant t;
    private static String daveId;

    @BeforeAll
    static void setUp() {
        t = newTenant("rbac");
        as(t.adminToken()).contentType(ContentType.JSON).body(Map.of("name", "menu", "public", true))
                .when().post(t.path("/items")).then().statusCode(200);
        daveId = anonymous().contentType(ContentType.JSON)
                .body(Map.of("username", "dave", "password", "dave-pw"))
                .when().post(t.path("/users")).then().statusCode(200)
                .extract().path("entities[0].uuid");
        anonymous().contentType(ContentType.JSON)
                .body(Map.of("username", "alex", "password", "alex-pw"))
                .when().post(t.path("/users")).then().statusCode(200);
    }

    @Test
    void newAppsHaveBuiltInRoles() {
        as(t.adminToken()).when().get(t.path("/roles"))
                .then().statusCode(200)
                .body("entities.name", hasItems("admin", "default", "guest"));
        as(t.adminToken()).when().get(t.path("/roles/default/permissions"))
                .then().statusCode(200)
                .body("data", hasItem("get,post,put,delete:/users/${user}/**"));
    }

    @Test
    void guestRoleGovernsUnauthenticatedRequests() {
        anonymous().when().get(t.path("/items")).then().statusCode(401).body("error", equalTo("unauthorized"));
        anonymous().contentType(ContentType.JSON).body(Map.of("name", "x"))
                .when().post(t.path("/items")).then().statusCode(401);
        anonymous().when().get(t.path("/users/dave")).then().statusCode(401);

        // Opening a path to guests takes effect immediately.
        as(t.adminToken()).contentType(ContentType.JSON).body(Map.of("permission", "get:/items/**"))
                .when().post(t.path("/roles/guest/permissions")).then().statusCode(200);
        anonymous().when().get(t.path("/items/menu")).then().statusCode(200)
                .body("entities[0].name", equalTo("menu"));
        as(t.adminToken()).queryParam("permission", "get:/items/**")
                .when().delete(t.path("/roles/guest/permissions")).then().statusCode(200);
        anonymous().when().get(t.path("/items")).then().statusCode(401);
    }

    @Test
    void usersCanOnlyEditTheirOwnPaths() {
        anonymous().contentType(ContentType.JSON)
                .body(Map.of("grant_type", "password", "username", "dave", "password", "bad"))
                .when().post(t.path("/token")).then().statusCode(400).body("error", equalTo("invalid_grant"));

        String dave = anonymous().contentType(ContentType.URLENC)
                .formParam("grant_type", "password").formParam("username", "dave").formParam("password", "dave-pw")
                .when().post(t.path("/token"))
                .then().statusCode(200)
                .body("token_type", equalTo("Bearer"))
                .body("refresh_token", notNullValue())
                .body("user.uuid", equalTo(daveId))
                .body("user", not(hasKey("password")))
                .extract().path("access_token");

        as(dave).when().get(t.path("/items")).then().statusCode(200);
        as(dave).when().get(t.path("/users/alex")).then().statusCode(200)
                .body("entities[0]", not(hasKey("password")));
        as(dave).contentType(ContentType.JSON).body(Map.of("name", "x"))
                .when().post(t.path("/items")).then().statusCode(403).body("error", equalTo("forbidden"));

        as(dave).contentType(ContentType.JSON).body(Map.of("bio", "mine"))
                .when().put(t.path("/users/dave")).then().statusCode(200);
        as(dave).contentType(ContentType.JSON).body(Map.of("bio", "mine"))
                .when().put(t.path("/users/" + daveId)).then().statusCode(200);
        as(dave).when().post(t.path("/users/dave/likes/items/menu")).then().statusCode(200);

        as(dave).contentType(ContentType.JSON).body(Map.of("bio", "not mine"))
                .when().put(t.path("/users/alex")).then().statusCode(403);
        as(dave).when().delete(t.path("/users/alex")).then().statusCode(403);
        as(dave).when().post(t.path("/users/alex/likes/items/menu")).then().statusCode(403);

        // No self-escalation through /users/${user}/**.
        as(dave).when().post(t.path("/users/dave/roles/admin")).then().statusCode(403);
        as(dave).contentType(ContentType.JSON).body(Map.of("permission", "*:/**"))
                .when().post(t.path("/users/dave/permissions")).then().statusCode(403);
    }

    @Test
    void groupInheritedRolesAndUserOverrides() {
        String admin = t.adminToken();
        String alex = userToken(t, "alex", "alex-pw");

        as(admin).contentType(ContentType.JSON).body(Map.of("name", "curator"))
                .when().post(t.path("/roles")).then().statusCode(200);
        as(admin).contentType(ContentType.JSON).body(Map.of("permission", "post,put:/items/**"))
                .when().post(t.path("/roles/curator/permissions")).then().statusCode(200);
        as(admin).contentType(ContentType.JSON).body(Map.of("path", "curators"))
                .when().post(t.path("/groups")).then().statusCode(200);
        as(admin).when().post(t.path("/groups/curators/roles/curator")).then().statusCode(200);

        as(alex).contentType(ContentType.JSON).body(Map.of("name", "a1"))
                .when().post(t.path("/items")).then().statusCode(403);
        as(admin).when().post(t.path("/groups/curators/users/alex")).then().statusCode(200);
        as(alex).contentType(ContentType.JSON).body(Map.of("name", "a1"))
                .when().post(t.path("/items")).then().statusCode(200);
        as(alex).when().delete(t.path("/items/a1")).then().statusCode(403);

        as(admin).contentType(ContentType.JSON).body(Map.of("permission", "delete:/items/*"))
                .when().post(t.path("/users/alex/permissions")).then().statusCode(200);
        as(alex).when().delete(t.path("/items/a1")).then().statusCode(200);

        as(admin).when().delete(t.path("/groups/curators/users/alex")).then().statusCode(200);
        as(alex).contentType(ContentType.JSON).body(Map.of("name", "a2"))
                .when().post(t.path("/items")).then().statusCode(403);
    }

    @Test
    void appClientCredentialsAndTokenLifecycle() {
        Map<String, String> creds = as(t.adminToken())
                .when().post("/management/orgs/" + t.org() + "/apps/" + t.app() + "/credentials")
                .then().statusCode(200).extract().path("data.credentials");
        String client = anonymous().auth().preemptive().basic(creds.get("client_id"), creds.get("client_secret"))
                .contentType(ContentType.URLENC).formParam("grant_type", "client_credentials")
                .when().post(t.path("/token"))
                .then().statusCode(200).extract().path("access_token");
        as(client).contentType(ContentType.JSON).body(Map.of("name", "from-client"))
                .when().post(t.path("/items")).then().statusCode(200);
        as(client).when().get("/management/orgs/" + t.org() + "/apps").then().statusCode(403);

        Map<String, Object> login = anonymous().contentType(ContentType.JSON)
                .body(Map.of("grant_type", "password", "username", "dave", "password", "dave-pw"))
                .when().post(t.path("/token")).then().statusCode(200).extract().as(Map.class);
        String access = (String) login.get("access_token");
        String refresh = (String) login.get("refresh_token");

        String renewed = anonymous().contentType(ContentType.JSON)
                .body(Map.of("grant_type", "refresh_token", "refresh_token", refresh))
                .when().post(t.path("/token")).then().statusCode(200).extract().path("access_token");
        anonymous().contentType(ContentType.JSON)
                .body(Map.of("grant_type", "refresh_token", "refresh_token", refresh))
                .when().post(t.path("/token")).then().statusCode(400).body("error", equalTo("invalid_grant"));

        anonymous().contentType(ContentType.JSON).body(Map.of("token", access))
                .when().post(t.path("/token/revoke")).then().statusCode(200);
        as(access).when().get(t.path("/items")).then().statusCode(401).body("error", equalTo("invalid_token"));
        as(renewed).when().get(t.path("/items")).then().statusCode(200);
        as("not.a.jwt").when().get(t.path("/items")).then().statusCode(401);
    }
}
