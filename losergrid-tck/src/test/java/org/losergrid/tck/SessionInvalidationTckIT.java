package org.losergrid.tck;

import static org.hamcrest.Matchers.equalTo;

import io.restassured.http.ContentType;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Session invalidation: password changes, user deletion and {@code revoketokens} end every
 * access and refresh token issued before, while a fresh login keeps working.
 */
class SessionInvalidationTckIT extends TckSupport {

    /** Access and refresh token of one login. */
    record Login(String access, String refresh) {
    }

    private static Login adminLogin(String username, String password) {
        Map<String, Object> body = anonymous().contentType(ContentType.JSON)
                .body(Map.of("grant_type", "password", "username", username, "password", password))
                .when().post("/management/token").then().statusCode(200).extract().as(Map.class);
        return new Login((String) body.get("access_token"), (String) body.get("refresh_token"));
    }

    private static Login userLogin(Tenant t, String username, String password) {
        Map<String, Object> body = anonymous().contentType(ContentType.JSON)
                .body(Map.of("grant_type", "password", "username", username, "password", password))
                .when().post(t.path("/token")).then().statusCode(200).extract().as(Map.class);
        return new Login((String) body.get("access_token"), (String) body.get("refresh_token"));
    }

    private static void signUp(Tenant t, String username) {
        anonymous().contentType(ContentType.JSON)
                .body(Map.of("username", username, "password", "pw-" + username))
                .when().post(t.path("/users")).then().statusCode(200);
    }

    private static void assertAdminSessionDead(Tenant t, Login old) {
        as(old.access()).when().get("/management/orgs/" + t.org() + "/apps")
                .then().statusCode(401).body("error", equalTo("invalid_token"));
        anonymous().contentType(ContentType.JSON)
                .body(Map.of("grant_type", "refresh_token", "refresh_token", old.refresh()))
                .when().post("/management/token").then().statusCode(400).body("error", equalTo("invalid_grant"));
    }

    private static void assertAdminSessionWorks(Tenant t, Login login) {
        as(login.access()).when().get("/management/orgs/" + t.org() + "/apps").then().statusCode(200);
        String renewed = anonymous().contentType(ContentType.JSON)
                .body(Map.of("grant_type", "refresh_token", "refresh_token", login.refresh()))
                .when().post("/management/token").then().statusCode(200).extract().path("access_token");
        as(renewed).when().get("/management/orgs/" + t.org() + "/apps").then().statusCode(200);
    }

    private static void assertUserSessionDead(Tenant t, Login old) {
        as(old.access()).when().get(t.path("/users/me"))
                .then().statusCode(401).body("error", equalTo("invalid_token"));
        anonymous().contentType(ContentType.JSON)
                .body(Map.of("grant_type", "refresh_token", "refresh_token", old.refresh()))
                .when().post(t.path("/token")).then().statusCode(400).body("error", equalTo("invalid_grant"));
    }

    private static void assertUserSessionWorks(Tenant t, Login login) {
        as(login.access()).when().get(t.path("/users/me")).then().statusCode(200);
        String renewed = anonymous().contentType(ContentType.JSON)
                .body(Map.of("grant_type", "refresh_token", "refresh_token", login.refresh()))
                .when().post(t.path("/token")).then().statusCode(200).extract().path("access_token");
        as(renewed).when().get(t.path("/users/me")).then().statusCode(200);
    }

    @Test
    void adminPasswordChangeEndsAccessAndRefreshTokens() {
        Tenant t = newTenant("sess-admin");
        String oldPw = t.admin().replace("admin-", "pw-");
        Login stolen = adminLogin(t.admin(), oldPw);
        Login other = adminLogin(t.admin(), oldPw);
        assertAdminSessionWorks(t, adminLogin(t.admin(), oldPw));

        as(stolen.access()).contentType(ContentType.JSON)
                .body(Map.of("oldpassword", oldPw, "newpassword", "new-" + oldPw))
                .when().put("/management/users/" + t.admin() + "/password").then().statusCode(200);

        assertAdminSessionDead(t, stolen);
        assertAdminSessionDead(t, other);
        assertAdminSessionWorks(t, adminLogin(t.admin(), "new-" + oldPw));
    }

    @Test
    void adminPasswordResetBySysadminEndsTheAdminsSessions() {
        Tenant t = newTenant("sess-reset");
        String oldPw = t.admin().replace("admin-", "pw-");
        Login victim = adminLogin(t.admin(), oldPw);

        as(superuserToken()).contentType(ContentType.JSON).body(Map.of("newpassword", "reset-" + oldPw))
                .when().put("/management/users/" + t.admin() + "/password").then().statusCode(200);

        assertAdminSessionDead(t, victim);
        assertAdminSessionWorks(t, adminLogin(t.admin(), "reset-" + oldPw));
    }

    @Test
    void userPasswordEndpointEndsAccessAndRefreshTokens() {
        Tenant t = newTenant("sess-pw");
        signUp(t, "dave");
        signUp(t, "eve");
        Login old = userLogin(t, "dave", "pw-dave");
        Login eve = userLogin(t, "eve", "pw-eve");

        as(old.access()).contentType(ContentType.JSON).body(Map.of("oldpassword", "pw-dave", "newpassword", "new-pw"))
                .when().put(t.path("/users/dave/password")).then().statusCode(200);

        assertUserSessionDead(t, old);
        assertUserSessionWorks(t, userLogin(t, "dave", "new-pw"));
        // Other users are not affected.
        assertUserSessionWorks(t, eve);
    }

    @Test
    void userPasswordFieldOnEntityUpdateEndsAccessAndRefreshTokens() {
        Tenant t = newTenant("sess-put");
        signUp(t, "dave");
        Login old = userLogin(t, "dave", "pw-dave");

        // The administrator sets a new password through a plain entity update.
        as(t.adminToken()).contentType(ContentType.JSON).body(Map.of("password", "put-pw"))
                .when().put(t.path("/users/dave")).then().statusCode(200);

        assertUserSessionDead(t, old);
        assertUserSessionWorks(t, userLogin(t, "dave", "put-pw"));
    }

    @Test
    void deletingAUserEndsItsAccessAndRefreshTokens() {
        Tenant t = newTenant("sess-del");
        signUp(t, "dave");
        Login old = userLogin(t, "dave", "pw-dave");
        as(old.access()).when().get(t.path("/users/me")).then().statusCode(200);

        as(t.adminToken()).when().delete(t.path("/users/dave")).then().statusCode(200);

        as(old.access()).when().get(t.path("/users/me"))
                .then().statusCode(401).body("error", equalTo("invalid_token"));
        anonymous().contentType(ContentType.JSON)
                .body(Map.of("grant_type", "refresh_token", "refresh_token", old.refresh()))
                .when().post(t.path("/token")).then().statusCode(400).body("error", equalTo("invalid_grant"));
        // Signing up with the same name makes a new user: the old tokens stay dead.
        signUp(t, "dave");
        as(old.access()).when().get(t.path("/users/me")).then().statusCode(401);
        assertUserSessionWorks(t, userLogin(t, "dave", "pw-dave"));
    }

    @Test
    void revokeTokensEndsEverySessionOfTheUser() {
        Tenant t = newTenant("sess-all");
        signUp(t, "dave");
        signUp(t, "eve");
        Login phone = userLogin(t, "dave", "pw-dave");
        Login laptop = userLogin(t, "dave", "pw-dave");
        Login eve = userLogin(t, "eve", "pw-eve");

        // Another user may not log dave out everywhere.
        as(eve.access()).when().put(t.path("/users/dave/revoketokens")).then().statusCode(403);
        anonymous().when().put(t.path("/users/dave/revoketokens")).then().statusCode(401);
        as(phone.access()).when().get(t.path("/users/me")).then().statusCode(200);

        // The user, from one device.
        as(phone.access()).when().put(t.path("/users/dave/revoketokens"))
                .then().statusCode(200).body("action", equalTo("revoked user tokens"));
        assertUserSessionDead(t, phone);
        assertUserSessionDead(t, laptop);
        assertUserSessionWorks(t, eve);

        // A fresh login works, and an administrator can do the same on the user's behalf.
        Login again = userLogin(t, "dave", "pw-dave");
        as(again.access()).when().get(t.path("/users/me")).then().statusCode(200);
        as(t.adminToken()).when().put(t.path("/users/dave/revoketokens")).then().statusCode(200);
        assertUserSessionDead(t, again);
        assertUserSessionWorks(t, userLogin(t, "dave", "pw-dave"));
    }
}
