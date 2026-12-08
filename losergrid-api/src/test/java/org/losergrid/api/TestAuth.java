package org.losergrid.api;

import static io.restassured.RestAssured.given;

import io.restassured.config.EncoderConfig;
import io.restassured.config.RestAssuredConfig;
import io.restassured.http.ContentType;
import io.restassured.specification.RequestSpecification;
import java.util.Map;

/** Token helpers for auth-enabled integration tests. */
final class TestAuth {

    private TestAuth() {
    }

    static String adminToken(String username, String password) {
        return given()
                .contentType(ContentType.JSON)
                .body(Map.of("grant_type", "password", "username", username, "password", password))
                .when().post("/management/token")
                .then().statusCode(200)
                .extract().path("access_token");
    }

    static String superuserToken() {
        return adminToken(AuthTestProfile.SUPERUSER, AuthTestProfile.SUPERUSER_PASSWORD);
    }

    static String userToken(String org, String app, String username, String password) {
        return given()
                .contentType(ContentType.JSON)
                .body(Map.of("grant_type", "password", "username", username, "password", password))
                .when().post("/" + org + "/" + app + "/token")
                .then().statusCode(200)
                .extract().path("access_token");
    }

    static RequestSpecification as(String token) {
        return given().header("Authorization", "Bearer " + token)
                // Send binary Content-Types exactly as given (no "; charset=ISO-8859-1").
                .config(RestAssuredConfig.config().encoderConfig(
                        EncoderConfig.encoderConfig().appendDefaultContentCharsetToContentTypeIfUndefined(false)));
    }
}
