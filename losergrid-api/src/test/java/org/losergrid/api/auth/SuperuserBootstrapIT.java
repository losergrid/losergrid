package org.losergrid.api.auth;

import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.notNullValue;

import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.TestProfile;
import io.restassured.http.ContentType;
import jakarta.inject.Inject;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.losergrid.api.AuthTestProfile;
import org.losergrid.api.config.CqlStorage;

/**
 * The configured superuser password is a bootstrap value: a restart must not undo a password
 * changed through the API, unless the operator sets the reset switch.
 */
@QuarkusTest
@TestProfile(AuthTestProfile.class)
class SuperuserBootstrapIT {

    private static final String ORIGINAL = "original-pw-1";
    private static final String CHANGED = "changed-pw-2";

    @Inject
    AuthService authService;

    @Inject
    CqlStorage storage;

    @Test
    void changedPasswordSurvivesRestartWithOriginalConfig() {
        String name = newName();
        authService.bootstrapSuperuser(name, Optional.of(ORIGINAL), false);
        assertThat(storage.auth().findAdminUser(name)).hasValueSatisfying(u -> assertThat(u.sysadmin()).isTrue());
        assertLogin(name, ORIGINAL, 200);

        changePasswordThroughApi(name, CHANGED);

        // Restart: bootstrap runs again with the original configuration.
        authService.bootstrapSuperuser(name, Optional.of(ORIGINAL), false);
        assertLogin(name, CHANGED, 200);
        assertLogin(name, ORIGINAL, 400);
    }

    @Test
    void resetSwitchOverwritesChangedPassword() {
        String name = newName();
        authService.bootstrapSuperuser(name, Optional.of(ORIGINAL), false);
        changePasswordThroughApi(name, CHANGED);

        authService.bootstrapSuperuser(name, Optional.of(ORIGINAL), true);

        assertLogin(name, ORIGINAL, 200);
        assertLogin(name, CHANGED, 400);
    }

    @Test
    void noSuperuserIsCreatedWithoutConfiguredPassword() {
        String name = newName();
        authService.bootstrapSuperuser(name, Optional.empty(), false);
        assertThat(storage.auth().findAdminUser(name)).isEmpty();

        authService.bootstrapSuperuser(name, Optional.empty(), true);
        assertThat(storage.auth().findAdminUser(name)).isEmpty();
    }

    private static String newName() {
        return "bootstrap-" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
    }

    /** The same request the Admin API handles for {@code PUT /management/users/{username}/password}. */
    private static void changePasswordThroughApi(String name, String newPassword) {
        String superuserToken = given()
                .contentType(ContentType.JSON)
                .body(Map.of("grant_type", "password", "username", AuthTestProfile.SUPERUSER,
                        "password", AuthTestProfile.SUPERUSER_PASSWORD))
                .when().post("/management/token")
                .then().statusCode(200)
                .extract().path("access_token");
        given().header("Authorization", "Bearer " + superuserToken).contentType(ContentType.JSON)
                .body(Map.of("newpassword", newPassword))
                .when().put("/management/users/" + name + "/password")
                .then().statusCode(200);
    }

    private static void assertLogin(String name, String password, int status) {
        var response = given().contentType(ContentType.JSON)
                .body(Map.of("grant_type", "password", "username", name, "password", password))
                .when().post("/management/token")
                .then().statusCode(status);
        if (status == 200) {
            response.body("access_token", notNullValue());
        } else {
            response.body("error", equalTo("invalid_grant"));
        }
    }
}
