package org.losergrid.tck;

import io.restassured.RestAssured;
import io.restassured.config.EncoderConfig;
import io.restassured.config.RestAssuredConfig;
import io.restassured.http.ContentType;
import io.restassured.specification.RequestSpecification;
import java.time.Duration;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.extension.ExtendWith;

/**
 * Base class for TCK suites: a running server, token helpers and a fresh org and app per suite.
 */
@ExtendWith(LoserGridServer.class)
abstract class TckSupport {

    /** Organization, application and an org-admin token created for one suite. */
    record Tenant(String org, String app, String appId, String admin, String adminToken) {

        /** {@code /{org}/{app}} prefix for application data paths. */
        String path(String rest) {
            return "/" + org + "/" + app + rest;
        }
    }

    @BeforeAll
    static void configureRestAssured() {
        RestAssured.baseURI = LoserGridServer.baseUrl();
        RestAssured.port = -1;
        RestAssured.basePath = "";
        RestAssured.enableLoggingOfRequestAndResponseIfValidationFails();
        // Send Content-Types exactly as given (no "; charset=ISO-8859-1" on binary bodies).
        RestAssured.config = RestAssuredConfig.config().encoderConfig(
                EncoderConfig.encoderConfig().appendDefaultContentCharsetToContentTypeIfUndefined(false));
    }

    static RequestSpecification anonymous() {
        return RestAssured.given();
    }

    static RequestSpecification as(String token) {
        return RestAssured.given().header("Authorization", "Bearer " + token);
    }

    static String superuserToken() {
        return adminToken(LoserGridServer.SUPERUSER, LoserGridServer.SUPERUSER_PASSWORD);
    }

    static String adminToken(String username, String password) {
        return anonymous().contentType(ContentType.JSON)
                .body(Map.of("grant_type", "password", "username", username, "password", password))
                .when().post("/management/token")
                .then().statusCode(200)
                .extract().path("access_token");
    }

    static String userToken(Tenant t, String username, String password) {
        return anonymous().contentType(ContentType.JSON)
                .body(Map.of("grant_type", "password", "username", username, "password", password))
                .when().post(t.path("/token"))
                .then().statusCode(200)
                .extract().path("access_token");
    }

    /** Creates an org with its own admin user, and one app, using the superuser. */
    static Tenant newTenant(String label) {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        String org = ("tck-" + label + "-" + suffix).toLowerCase(Locale.ROOT);
        String admin = "admin-" + suffix;
        String password = "pw-" + suffix;
        as(superuserToken()).contentType(ContentType.JSON)
                .body(Map.of("organization", org, "username", admin, "email", admin + "@tck.test",
                        "password", password))
                .when().post("/management/organizations")
                .then().statusCode(200);
        String token = adminToken(admin, password);
        String appId = as(token).contentType(ContentType.JSON)
                .body(Map.of("name", "app"))
                .when().post("/management/orgs/" + org + "/apps")
                .then().statusCode(200)
                .extract().path("data.application.uuid");
        return new Tenant(org, "app", appId, admin, token);
    }

    /** Retries {@code check} until it passes or {@code timeout} runs out (for async indexing). */
    static void eventually(Duration timeout, Runnable check) {
        long deadline = System.nanoTime() + timeout.toNanos();
        AssertionError last = null;
        while (System.nanoTime() < deadline) {
            try {
                check.run();
                return;
            } catch (AssertionError e) {
                last = e;
            }
            try {
                Thread.sleep(200);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new AssertionError(e);
            }
        }
        throw last != null ? last : new AssertionError("condition never held within " + timeout);
    }
}
