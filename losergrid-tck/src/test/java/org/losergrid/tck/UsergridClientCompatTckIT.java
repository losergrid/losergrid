package org.losergrid.tck;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.notNullValue;

import io.restassured.http.ContentType;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Behavior the Apache Usergrid SDKs rely on (found by running the Node.js SDK against LoserGrid,
 * see {@code sdk-check/}): singular collection names, {@code /users/me}, {@code revoketoken},
 * multipart uploads, connecting by target UUID, {@code /connections/{verb}} and PUT-creates.
 */
class UsergridClientCompatTckIT extends TckSupport {

    /** Signs up a user as a guest, through the singular {@code /user} path the SDKs use. */
    private String signUp(Tenant t, String username) {
        anonymous().contentType(ContentType.JSON)
                .body(Map.of("type", "user", "username", username, "password", "pw-" + username))
                .when().post(t.path("/user"))
                .then().statusCode(200)
                .body("path", equalTo("/users"))
                .body("entities[0].type", equalTo("user"))
                .body("entities[0].username", equalTo(username));
        return userToken(t, username, "pw-" + username);
    }

    @Test
    void singularBuiltInCollectionNamesAreAliases() {
        Tenant t = newTenant("alias");
        String token = signUp(t, "dave");
        as(t.adminToken()).when().get(t.path("/user/dave")).then().statusCode(200)
                .body("path", equalTo("/users/" + as(t.adminToken()).get(t.path("/users/dave")).path("entities[0].uuid")));
        as(t.adminToken()).queryParam("ql", "select * where username = 'dave'").when().get(t.path("/user"))
                .then().statusCode(200).body("path", equalTo("/users"));
        // Other collection names are not touched.
        as(t.adminToken()).contentType(ContentType.JSON).body(Map.of("name", "x"))
                .when().post(t.path("/dishes")).then().statusCode(200).body("path", equalTo("/dishes"));
        assertThat(token).isNotBlank();
    }

    @Test
    void tokenResponseCarriesTheUser() {
        Tenant t = newTenant("tokuser");
        signUp(t, "dave");
        anonymous().contentType(ContentType.URLENC)
                .formParam("grant_type", "password").formParam("username", "dave").formParam("password", "pw-dave")
                .when().post(t.path("/token"))
                .then().statusCode(200)
                .body("access_token", notNullValue())
                .body("expires_in", notNullValue())
                .body("user.username", equalTo("dave"))
                .body("user.uuid", notNullValue());
    }

    @Test
    void listEnvelopeEchoesParamsForCursorPaging() {
        Tenant t = newTenant("params");
        for (int i = 0; i < 3; i++) {
            as(t.adminToken()).contentType(ContentType.JSON).body(Map.of("name", "n" + i, "v", i))
                    .queryParam("sync", true)
                    .when().post(t.path("/things")).then().statusCode(200);
        }
        as(t.adminToken()).queryParam("ql", "select * where v >= 0").queryParam("limit", 2)
                .when().get(t.path("/things"))
                .then().statusCode(200)
                .body("path", equalTo("/things"))
                .body("params.ql[0]", equalTo("select * where v >= 0"))
                .body("params.limit[0]", equalTo("2"))
                .body("cursor", notNullValue());
    }

    @Test
    void usersMeReturnsTheCaller() {
        Tenant t = newTenant("me");
        String token = signUp(t, "dave");
        as(token).when().get(t.path("/users/me")).then().statusCode(200)
                .body("path", equalTo("/users"))
                .body("entities", hasSize(1))
                .body("entities[0].username", equalTo("dave"))
                .body("entities[0].activated", equalTo(true));
        anonymous().when().get(t.path("/users/me")).then().statusCode(401);
        // An org admin token is not an app user.
        as(t.adminToken()).when().get(t.path("/users/me")).then().statusCode(404)
                .body("error", equalTo("service_resource_not_found"));
    }

    @Test
    void revokeTokenLogsTheUserOut() {
        Tenant t = newTenant("revoke");
        String dave = signUp(t, "dave");
        String eve = signUp(t, "eve");
        String daveId = as(dave).get(t.path("/users/me")).path("entities[0].uuid");

        // Someone else's token cannot be revoked through another user's path.
        as(dave).queryParam("token", eve).when().put(t.path("/users/" + daveId + "/revoketoken"))
                .then().statusCode(400);
        as(eve).when().get(t.path("/users/me")).then().statusCode(200);

        as(dave).queryParam("token", dave).when().put(t.path("/users/" + daveId + "/revoketoken"))
                .then().statusCode(200).body("action", equalTo("revoked user token"));
        as(dave).when().get(t.path("/users/me")).then().statusCode(401);
    }

    @Test
    void multipartUploadCreatesAndUpdatesEntityAssets() {
        Tenant t = newTenant("multipart");
        String token = t.adminToken();
        byte[] png = {(byte) 0x89, 'P', 'N', 'G', 1, 2, 3, 4, 5};

        // POST creates a new entity holding the file.
        String uuid = as(token)
                .multiPart("file", "logo.png", png, "image/png").multiPart("name", "logo")
                .when().post(t.path("/pictures"))
                .then().statusCode(200)
                .body("entities[0].name", equalTo("logo"))
                .body("entities[0].file-metadata.content-type", equalTo("image/png"))
                .body("entities[0].file-metadata.content-length", equalTo(png.length))
                .extract().path("entities[0].uuid");
        assertThat(as(token).accept("image/png").when().get(t.path("/pictures/" + uuid))
                .then().statusCode(200).extract().asByteArray()).isEqualTo(png);

        // PUT stores the file on an existing entity.
        as(token).contentType(ContentType.JSON).body(Map.of("name", "second"))
                .when().post(t.path("/pictures")).then().statusCode(200);
        byte[] other = {1, 2, 3};
        as(token).multiPart("file", "x.bin", other, "application/octet-stream")
                .when().put(t.path("/pictures/second"))
                .then().statusCode(200)
                .body("entities[0].file-metadata.content-length", equalTo(other.length));
        assertThat(as(token).queryParam("download", true).when().get(t.path("/pictures/second"))
                .then().statusCode(200).extract().asByteArray()).isEqualTo(other);

        // A multipart body without a file part is a client error with a JSON body.
        as(token).multiPart("name", "nofile").when().post(t.path("/pictures"))
                .then().statusCode(400).body("error", equalTo("invalid_request"));
    }

    @Test
    void connectByTargetUuidAndListThroughConnectionsPath() {
        Tenant t = newTenant("conn");
        String token = t.adminToken();
        String a = as(token).contentType(ContentType.JSON).body(Map.of("name", "a"))
                .when().post(t.path("/nodes")).path("entities[0].uuid");
        String b = as(token).contentType(ContentType.JSON).body(Map.of("name", "b"))
                .when().post(t.path("/things")).path("entities[0].uuid");

        // Target named by UUID alone; its collection (things) is looked up.
        as(token).when().post(t.path("/nodes/a/likes/" + b)).then().statusCode(200)
                .body("entities[0].uuid", equalTo(b));
        as(token).when().get(t.path("/nodes/" + a + "/connections/likes")).then().statusCode(200)
                .body("entities", hasSize(1))
                .body("entities[0].uuid", equalTo(b))
                .body("entities[0].metadata.path", equalTo("/nodes/" + a + "/likes/" + b))
                .body("entities[0].metadata.connecting.likes", equalTo("/nodes/" + a + "/likes/" + b + "/connecting/likes"));
        as(token).when().get(t.path("/things/" + b + "/connecting/likes")).then().statusCode(200)
                .body("entities", hasSize(1))
                .body("entities[0].uuid", equalTo(a))
                .body("entities[0].metadata.connections.likes", equalTo("/things/" + b + "/connecting/" + a + "/likes"));

        as(token).when().delete(t.path("/nodes/a/likes/" + b)).then().statusCode(200);
        as(token).when().get(t.path("/nodes/a/likes")).then().statusCode(200).body("entities", hasSize(0));

        // A name without a collection is still ambiguous.
        as(token).when().post(t.path("/nodes/a/likes/b")).then().statusCode(400);
        as(token).when().post(t.path("/nodes/a/likes/" + java.util.UUID.randomUUID())).then().statusCode(404);
    }

    @Test
    void entitiesAreAddressableByTheirSingularType() {
        Tenant t = newTenant("singular");
        String token = t.adminToken();
        // The entity's "type" is "dish"; SDKs save, delete and connect through /dish/{uuid}.
        String a = as(token).contentType(ContentType.JSON).body(Map.of("name", "pizza", "price", 12))
                .when().post(t.path("/dishes")).then().statusCode(200)
                .body("entities[0].type", equalTo("dish")).extract().path("entities[0].uuid");
        String b = as(token).contentType(ContentType.JSON).body(Map.of("name", "pasta"))
                .when().post(t.path("/dishes")).then().statusCode(200).extract().path("entities[0].uuid");

        as(token).contentType(ContentType.JSON).body(Map.of("price", 15))
                .when().put(t.path("/dish/" + a)).then().statusCode(200)
                .body("path", equalTo("/dishes/" + a)).body("entities[0].price", equalTo(15));
        as(token).when().get(t.path("/dish/pizza")).then().statusCode(200).body("entities[0].uuid", equalTo(a));
        as(token).when().post(t.path("/dish/" + a + "/likes/dish/" + b)).then().statusCode(200);
        as(token).when().get(t.path("/dishes/" + a + "/likes")).then().statusCode(200)
                .body("entities[0].uuid", equalTo(b));
        as(token).when().delete(t.path("/dish/" + b)).then().statusCode(200);
        as(token).when().get(t.path("/dishes/" + b)).then().statusCode(404);
    }

    @Test
    void singularTypePathsAreCheckedAgainstTheCollectionPermissions() {
        Tenant t = newTenant("singperm");
        String admin = t.adminToken();
        String id = as(admin).contentType(ContentType.JSON).body(Map.of("name", "secret"))
                .when().post(t.path("/vaults")).then().statusCode(200).extract().path("entities[0].uuid");
        String dave = signUp(t, "dave");
        // The default role may read everything but only write under /users/${user}.
        as(dave).when().get(t.path("/vault/" + id)).then().statusCode(200);
        as(dave).contentType(ContentType.JSON).body(Map.of("name", "hacked"))
                .when().put(t.path("/vault/" + id)).then().statusCode(403);
        as(dave).when().delete(t.path("/vault/" + id)).then().statusCode(403);
    }

    @Test
    void requestedTokenTtlIsHonoredUpToTheConfiguredMaximum() {
        Tenant t = newTenant("ttl");
        signUp(t, "dave");
        anonymous().contentType(ContentType.JSON)
                .body(Map.of("grant_type", "password", "username", "dave", "password", "pw-dave", "ttl", 500_000))
                .when().post(t.path("/token")).then().statusCode(200).body("expires_in", equalTo(500));
        anonymous().contentType(ContentType.JSON)
                .body(Map.of("grant_type", "password", "username", "dave", "password", "pw-dave", "ttl", 99_999_999_999L))
                .when().post(t.path("/token")).then().statusCode(200).body("expires_in", equalTo(3600));
        anonymous().contentType(ContentType.JSON)
                .body(Map.of("grant_type", "password", "username", "dave", "password", "pw-dave", "ttl", "soon"))
                .when().post(t.path("/token")).then().statusCode(400);
    }

    @Test
    void usersChangeTheirPasswordWithTheOldOne() {
        Tenant t = newTenant("pwchange");
        String dave = signUp(t, "dave");
        as(dave).contentType(ContentType.JSON).body(Map.of("oldpassword", "wrong", "newpassword", "new-pw"))
                .when().put(t.path("/users/dave/password")).then().statusCode(400);
        as(dave).contentType(ContentType.JSON).body(Map.of("oldpassword", "pw-dave", "newpassword", "new-pw"))
                .when().put(t.path("/users/dave/password")).then().statusCode(200)
                .body("action", equalTo("set user password"));
        anonymous().contentType(ContentType.JSON)
                .body(Map.of("grant_type", "password", "username", "dave", "password", "pw-dave"))
                .when().post(t.path("/token")).then().statusCode(400);
        anonymous().contentType(ContentType.JSON)
                .body(Map.of("grant_type", "password", "username", "dave", "password", "new-pw"))
                .when().post(t.path("/token")).then().statusCode(200);
        // A user cannot skip the old password. The change ended dave's old token, so log in again.
        as(userToken(t, "dave", "new-pw")).contentType(ContentType.JSON).body(Map.of("newpassword", "x"))
                .when().put(t.path("/users/dave/password")).then().statusCode(400);
    }

    @Test
    void putAndDeleteOnACollectionWithQlActOnTheMatches() {
        Tenant t = newTenant("byquery");
        String token = t.adminToken();
        for (int i = 1; i <= 4; i++) {
            as(token).contentType(ContentType.JSON).body(Map.of("name", "w" + i, "size", i, "color", "red"))
                    .queryParam("sync", true).when().post(t.path("/widgets")).then().statusCode(200);
        }
        eventually(java.time.Duration.ofSeconds(15), () ->
                as(token).queryParam("ql", "size >= 3").when().get(t.path("/widgets"))
                        .then().statusCode(200).body("entities", hasSize(2)));

        as(token).contentType(ContentType.JSON).body(Map.of("color", "blue")).queryParam("ql", "size >= 3")
                .when().put(t.path("/widgets")).then().statusCode(200)
                .body("entities", hasSize(2)).body("entities[0].color", equalTo("blue"));
        as(token).when().get(t.path("/widgets/w1")).then().body("entities[0].color", equalTo("red"));
        as(token).when().get(t.path("/widgets/w4")).then().body("entities[0].color", equalTo("blue"));

        // DELETE without a query is refused, with one it removes the matches.
        as(token).when().delete(t.path("/widgets")).then().statusCode(400);
        as(token).queryParam("ql", "size >= 3").when().delete(t.path("/widgets"))
                .then().statusCode(200).body("entities", hasSize(2));
        as(token).when().get(t.path("/widgets/w3")).then().statusCode(404);
        as(token).when().get(t.path("/widgets/w1")).then().statusCode(200);
    }

    @Test
    void putToACollectionWithoutAnIdCreatesTheEntity() {
        Tenant t = newTenant("putcoll");
        as(t.adminToken()).contentType(ContentType.JSON).body(Map.of("type", "gizmo", "size", 1))
                .when().put(t.path("/gizmos")).then().statusCode(200)
                .body("entities[0].size", equalTo(1)).body("path", equalTo("/gizmos"));
    }

    @Test
    void putToAnUnknownNameCreatesTheEntity() {
        Tenant t = newTenant("putcreate");
        String token = t.adminToken();
        String uuid = as(token).contentType(ContentType.JSON).body(Map.of("type", "gadget", "size", 3))
                .when().put(t.path("/gadgets/widget"))
                .then().statusCode(200)
                .body("entities[0].name", equalTo("widget"))
                .body("entities[0].size", equalTo(3))
                .extract().path("entities[0].uuid");
        // The second PUT updates it.
        as(token).contentType(ContentType.JSON).body(Map.of("size", 4))
                .when().put(t.path("/gadgets/widget"))
                .then().statusCode(200).body("entities[0].uuid", equalTo(uuid)).body("entities[0].size", equalTo(4));
        // An unknown UUID is not created.
        as(token).contentType(ContentType.JSON).body(Map.of("size", 1))
                .when().put(t.path("/gadgets/" + java.util.UUID.randomUUID())).then().statusCode(404);
    }
}
