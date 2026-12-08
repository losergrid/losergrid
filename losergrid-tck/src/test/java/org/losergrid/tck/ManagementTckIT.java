package org.losergrid.tck;

import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.greaterThan;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.hasKey;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.notNullValue;

import io.restassured.http.ContentType;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** Management plane: status, organizations, applications, admin users and tokens. */
class ManagementTckIT extends TckSupport {

    @Test
    void statusAndHealthArePublic() {
        anonymous().when().get("/status").then().statusCode(200)
                .body("status", equalTo("ok"))
                .body("timestamp", greaterThan(0L));
        anonymous().when().get("/q/health/ready").then().statusCode(200).body("status", equalTo("UP"));
    }

    @Test
    void organizationAndApplicationLifecycle() {
        String su = superuserToken();
        String org = "tck-mgmt-" + UUID.randomUUID().toString().substring(0, 8);

        anonymous().contentType(ContentType.JSON).body(Map.of("organization", org))
                .when().post("/management/organizations")
                .then().statusCode(401).body("error", equalTo("unauthorized"));

        as(su).contentType(ContentType.JSON)
                .body(Map.of("organization", org.toUpperCase(), "username", org + "-owner",
                        "email", "owner@" + org + ".test", "password", "owner-pw"))
                .when().post("/management/organizations")
                .then().statusCode(200)
                .body("action", equalTo("post"))
                .body("status", equalTo("ok"))
                .body("data.organization.name", equalTo(org))
                .body("data.organization.uuid", notNullValue())
                .body("data.owner.username", equalTo(org + "-owner"))
                .body("data.owner", not(hasKey("password")));

        as(su).contentType(ContentType.JSON).body(Map.of("organization", org))
                .when().post("/management/organizations")
                .then().statusCode(409).body("error", equalTo("organization_exists"));

        String owner = adminToken(org + "-owner", "owner-pw");
        as(owner).when().get("/management/organizations/" + org)
                .then().statusCode(200).body("data.organization.name", equalTo(org));
        as(owner).when().get("/management/users/me")
                .then().statusCode(200).body("data.user.organizations", hasItem(org));

        String appId = as(owner).contentType(ContentType.JSON).body(Map.of("name", "Sandbox"))
                .when().post("/management/orgs/" + org + "/apps")
                .then().statusCode(200)
                .body("data.application.name", equalTo("sandbox"))
                .body("data.application.orgName", equalTo(org))
                .extract().path("data.application.uuid");
        as(owner).contentType(ContentType.JSON).body(Map.of("name", "sandbox"))
                .when().post("/management/orgs/" + org + "/apps")
                .then().statusCode(409).body("error", equalTo("application_exists"));
        as(owner).when().get("/management/orgs/" + org + "/apps")
                .then().statusCode(200).body("data.applications.name", hasItem("sandbox"));
        as(owner).when().get("/management/organizations/" + org + "/apps/sandbox")
                .then().statusCode(200).body("data.application.uuid", equalTo(appId));
        // Only someone allowed into every org learns that an org does not exist.
        as(owner).contentType(ContentType.JSON).body(Map.of("name", "x"))
                .when().post("/management/orgs/tck-missing-org/apps")
                .then().statusCode(403);
        as(su).contentType(ContentType.JSON).body(Map.of("name", "x"))
                .when().post("/management/orgs/tck-missing-org/apps")
                .then().statusCode(404).body("error", equalTo("organization_not_found"));

        // A second admin, added by the owner, can manage the org.
        as(owner).contentType(ContentType.JSON)
                .body(Map.of("username", org + "-second", "password", "second-pw"))
                .when().post("/management/orgs/" + org + "/users")
                .then().statusCode(200);
        String second = adminToken(org + "-second", "second-pw");
        as(second).when().get("/management/orgs/" + org + "/apps").then().statusCode(200);
        as(owner).when().get("/management/orgs/" + org + "/users")
                .then().statusCode(200).body("data.users.username", hasItem(org + "-second"));
        as(owner).when().delete("/management/orgs/" + org + "/users/" + org + "-second").then().statusCode(200);
        as(second).when().get("/management/orgs/" + org + "/apps").then().statusCode(403);
    }

    @Test
    void managementTokenGrants() {
        Tenant t = newTenant("tokens");

        anonymous().contentType(ContentType.JSON)
                .body(Map.of("grant_type", "password", "username", t.admin(), "password", "wrong"))
                .when().post("/management/token")
                .then().statusCode(400).body("error", equalTo("invalid_grant"));
        anonymous().contentType(ContentType.JSON).body(Map.of("grant_type", "implicit"))
                .when().post("/management/token")
                .then().statusCode(400).body("error", equalTo("unsupported_grant_type"));

        Map<String, String> creds = as(t.adminToken()).when().post("/management/orgs/" + t.org() + "/credentials")
                .then().statusCode(200).extract().path("data.credentials");
        String clientToken = anonymous().contentType(ContentType.URLENC)
                .formParam("grant_type", "client_credentials")
                .formParam("client_id", creds.get("client_id"))
                .formParam("client_secret", creds.get("client_secret"))
                .when().post("/management/token")
                .then().statusCode(200)
                .body("token_type", equalTo("Bearer"))
                .body("organization", equalTo(t.org()))
                .extract().path("access_token");
        as(clientToken).when().get("/management/orgs/" + t.org() + "/apps").then().statusCode(200);

        // Admin refresh and revoke.
        Map<String, Object> login = anonymous().contentType(ContentType.JSON)
                .body(Map.of("grant_type", "password", "username", t.admin(), "password",
                        t.admin().replace("admin-", "pw-")))
                .when().post("/management/token").then().statusCode(200).extract().as(Map.class);
        String renewed = anonymous().contentType(ContentType.JSON)
                .body(Map.of("grant_type", "refresh_token", "refresh_token", login.get("refresh_token")))
                .when().post("/management/token").then().statusCode(200).extract().path("access_token");
        anonymous().contentType(ContentType.URLENC).formParam("token", renewed)
                .when().post("/management/token/revoke").then().statusCode(200);
        as(renewed).when().get("/management/users/me").then().statusCode(401)
                .body("error", equalTo("invalid_token"));
        as((String) login.get("access_token")).when().get("/management/users/me").then().statusCode(200);

        // Rotating credentials invalidates the old secret.
        as(t.adminToken()).when().post("/management/orgs/" + t.org() + "/credentials").then().statusCode(200);
        anonymous().contentType(ContentType.JSON)
                .body(Map.of("grant_type", "client_credentials",
                        "client_id", creds.get("client_id"), "client_secret", creds.get("client_secret")))
                .when().post("/management/token")
                .then().statusCode(401).body("error", equalTo("invalid_client"));
    }

    @Test
    void adminPasswordChange() {
        Tenant t = newTenant("pw");
        String oldPw = t.admin().replace("admin-", "pw-");
        Tenant other = newTenant("pwother");

        anonymous().contentType(ContentType.JSON).body(Map.of("oldpassword", oldPw, "newpassword", "n"))
                .when().put("/management/users/" + t.admin() + "/password").then().statusCode(401);
        as(other.adminToken()).contentType(ContentType.JSON).body(Map.of("oldpassword", oldPw, "newpassword", "n"))
                .when().put("/management/users/" + t.admin() + "/password").then().statusCode(403);
        as(t.adminToken()).contentType(ContentType.JSON).body(Map.of("oldpassword", "wrong", "newpassword", "n"))
                .when().put("/management/users/" + t.admin() + "/password").then().statusCode(400)
                .body("error", equalTo("invalid_grant"));

        as(t.adminToken()).contentType(ContentType.JSON).body(Map.of("oldpassword", oldPw, "newpassword", "new-" + oldPw))
                .when().put("/management/users/" + t.admin() + "/password").then().statusCode(200);
        anonymous().contentType(ContentType.JSON)
                .body(Map.of("grant_type", "password", "username", t.admin(), "password", oldPw))
                .when().post("/management/token").then().statusCode(400).body("error", equalTo("invalid_grant"));
        adminToken(t.admin(), "new-" + oldPw);

        // The system administrator needs no old password.
        as(superuserToken()).contentType(ContentType.JSON).body(Map.of("newpassword", "reset-" + oldPw))
                .when().put("/management/users/" + other.admin() + "/password").then().statusCode(200);
        adminToken(other.admin(), "reset-" + oldPw);
    }
}
