package org.losergrid.tck;

import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.notNullValue;

import io.restassured.http.ContentType;
import io.restassured.response.Response;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * Token endpoint throttling. {@link LoserGridServer} lets five failed logins per identity
 * through in a burst and refills them over six seconds; every other limit is out of the way.
 */
class RateLimitTckIT extends TckSupport {

    private static Tenant t;

    @BeforeAll
    static void setUp() {
        t = newTenant("ratelimit");
    }

    private static Response login(String path, String username, String password) {
        return anonymous().contentType(ContentType.JSON)
                .body(Map.of("grant_type", "password", "username", username, "password", password))
                .when().post(path);
    }

    /** Fails logins until the server answers 429, which must happen within a few attempts. */
    private static Response failUntilThrottled(String path, String username) {
        for (int i = 0; i < 12; i++) {
            Response r = login(path, username, "wrong-password");
            if (r.statusCode() == 429) {
                return r;
            }
            r.then().statusCode(400).body("error", equalTo("invalid_grant"));
        }
        throw new AssertionError("no 429 after repeated failed logins for " + username);
    }

    private static void awaitRetryAfter(Response throttled) {
        long seconds = Long.parseLong(throttled.header("Retry-After"));
        try {
            Thread.sleep(seconds * 1000 + 300);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AssertionError(e);
        }
    }

    @Test
    void repeatedFailedAppLoginsAreThrottledThenRecover() {
        String user = "victim-" + UUID.randomUUID().toString().substring(0, 8);
        anonymous().contentType(ContentType.JSON)
                .body(Map.of("username", user, "password", "right-password"))
                .when().post(t.path("/users")).then().statusCode(200);

        Response throttled = failUntilThrottled(t.path("/token"), user);
        throttled.then()
                .header("Retry-After", notNullValue())
                .body("error", equalTo("too_many_requests"))
                .body("error_description", notNullValue());
        // Even the right password is refused while the identity is throttled.
        login(t.path("/token"), user, "right-password").then().statusCode(429);
        // Other accounts of the same app, from the same address, are not affected.
        login(t.path("/token"), t.admin(), "wrong").then().statusCode(400);

        awaitRetryAfter(throttled);
        login(t.path("/token"), user, "right-password").then()
                .statusCode(200).body("access_token", notNullValue());
    }

    @Test
    void repeatedFailedAdminLoginsAreThrottledThenRecover() {
        Response throttled = failUntilThrottled("/management/token", t.admin());
        throttled.then().header("Retry-After", notNullValue()).body("error", equalTo("too_many_requests"));

        awaitRetryAfter(throttled);
        // The admin's password is "pw-" plus the suffix of the generated name "admin-<suffix>".
        String password = "pw-" + t.admin().substring("admin-".length());
        login("/management/token", t.admin(), password).then().statusCode(200);
    }

    @Test
    void failedClientCredentialsAreThrottled() {
        String clientId = "no-such-client-" + UUID.randomUUID();
        Response throttled = null;
        for (int i = 0; i < 12 && throttled == null; i++) {
            Response r = anonymous().contentType(ContentType.JSON)
                    .body(Map.of("grant_type", "client_credentials", "client_id", clientId,
                            "client_secret", "nope"))
                    .when().post(t.path("/token"));
            if (r.statusCode() == 429) {
                throttled = r;
            } else {
                r.then().statusCode(401);
            }
        }
        if (throttled == null) {
            throw new AssertionError("client_credentials failures were never throttled");
        }
        throttled.then().header("Retry-After", notNullValue()).body("error", equalTo("too_many_requests"));
    }
}
