package org.losergrid.api;

import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.notNullValue;
import static org.losergrid.api.TestAuth.as;

import com.datastax.oss.driver.api.core.cql.Row;
import com.datastax.oss.driver.api.core.cql.SimpleStatement;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.TestProfile;
import io.restassured.http.ContentType;
import jakarta.inject.Inject;
import java.io.ByteArrayInputStream;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.Map;
import java.util.Random;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.losergrid.api.asset.AssetStore;
import org.losergrid.api.config.CqlStorage;
import org.losergrid.core.exception.NotFoundException;

@QuarkusTest
@TestProfile(AuthAssetsTestProfile.class)
class Phase5AssetsIT {

    @Inject
    CqlStorage storage;

    @Inject
    AssetStore assets;

    @Test
    void binaryAssetsRoundTripThroughRustFs() throws Exception {
        String su = TestAuth.superuserToken();
        as(su).contentType(ContentType.JSON)
                .body(Map.of("organization", "media", "username", "mia", "password", "mia-pass"))
                .when().post("/management/organizations").then().statusCode(200);
        String mia = TestAuth.adminToken("mia", "mia-pass");
        String appId = as(mia).contentType(ContentType.JSON).body(Map.of("name", "photos"))
                .when().post("/management/orgs/media/apps").then().statusCode(200)
                .extract().path("data.application.uuid");

        String photoId = as(mia).contentType(ContentType.JSON).body(Map.of("name", "sunset", "caption", "Beach"))
                .when().post("/media/photos/pictures").then().statusCode(200)
                .extract().path("entities[0].uuid");

        // 1. Upload with a known Content-Length (streamed straight to S3).
        byte[] png = randomBytes(3 * 1024 * 1024 + 17, 1);
        as(mia).contentType("image/png").body(png)
                .when().put("/media/photos/pictures/sunset")
                .then().statusCode(200)
                .body("entities[0].uuid", equalTo(photoId))
                .body("entities[0].caption", equalTo("Beach"))
                .body("entities[0].file-metadata.content-type", equalTo("image/png"))
                .body("entities[0].file-metadata.content-length", equalTo(png.length))
                .body("entities[0].file-metadata.checksum", equalTo(md5(png)))
                .body("entities[0].file-metadata.etag", notNullValue());

        // file-metadata is persisted in Cassandra; the bytes are not.
        Row row = storage.session().execute(SimpleStatement.newInstance(
                "SELECT payload_json FROM losergrid_it.entities_by_id WHERE app_id = ? AND entity_id = ?",
                UUID.fromString(appId), UUID.fromString(photoId))).one();
        assertThat(row.getString("payload_json"))
                .contains("\"file-metadata\"", "\"checksum\":\"" + md5(png) + "\"")
                .hasSizeLessThan(1024);

        // 2. JSON GET still returns the entity; matching Accept or ?download=true returns the bytes.
        as(mia).when().get("/media/photos/pictures/sunset")
                .then().statusCode(200).contentType(ContentType.JSON)
                .body("entities[0].file-metadata.checksum", equalTo(md5(png)));
        byte[] viaAccept = as(mia).accept("image/png").when().get("/media/photos/pictures/sunset")
                .then().statusCode(200).contentType("image/png")
                .header("ETag", notNullValue())
                .extract().asByteArray();
        assertThat(viaAccept).isEqualTo(png);
        byte[] viaDownload = as(mia).queryParam("download", true).when().get("/media/photos/pictures/" + photoId)
                .then().statusCode(200).contentType("image/png")
                .extract().asByteArray();
        assertThat(md5(viaDownload)).isEqualTo(md5(png));

        // 3. Replace with a chunked upload of unknown length (spooled, then stored).
        byte[] pdf = randomBytes(200_000, 2);
        as(mia).contentType("application/pdf").body(new ByteArrayInputStream(pdf))
                .when().put("/media/photos/pictures/sunset")
                .then().statusCode(200)
                .body("entities[0].file-metadata.content-type", equalTo("application/pdf"))
                .body("entities[0].file-metadata.content-length", equalTo(pdf.length))
                .body("entities[0].file-metadata.checksum", equalTo(md5(pdf)));
        assertThat(as(mia).accept("application/pdf").when().get("/media/photos/pictures/sunset")
                .then().statusCode(200).extract().asByteArray()).isEqualTo(pdf);

        // 4. Clients cannot forge file-metadata through JSON.
        as(mia).contentType(ContentType.JSON)
                .body(Map.of("caption", "Dusk", "file-metadata", Map.of("checksum", "forged")))
                .when().put("/media/photos/pictures/sunset")
                .then().statusCode(200)
                .body("entities[0].caption", equalTo("Dusk"))
                .body("entities[0].file-metadata.checksum", equalTo(md5(pdf)));

        // 5. Errors: no asset, missing entity, too large, guest.
        as(mia).contentType(ContentType.JSON).body(Map.of("name", "empty"))
                .when().post("/media/photos/pictures").then().statusCode(200);
        as(mia).accept("image/png").when().get("/media/photos/pictures/empty")
                .then().statusCode(404).body("error", equalTo("asset_not_found"));
        as(mia).contentType("image/png").body(new byte[] {1, 2, 3})
                .when().put("/media/photos/pictures/missing")
                .then().statusCode(404).body("error", equalTo("entity_not_found"));
        as(mia).contentType("application/octet-stream").body(new byte[8 * 1024 * 1024 + 1])
                .when().put("/media/photos/pictures/empty")
                .then().statusCode(413).body("error", equalTo("asset_too_large"));
        given().contentType("image/png").body(new byte[] {1})
                .when().put("/media/photos/pictures/sunset")
                .then().statusCode(401);
        given().accept("image/png").when().get("/media/photos/pictures/sunset")
                .then().statusCode(401);

        // 6. A user can attach a binary (an avatar) to their own user entity only.
        given().contentType(ContentType.JSON).body(Map.of("username", "pat", "password", "pat-pass"))
                .when().post("/media/photos/users").then().statusCode(200);
        given().contentType(ContentType.JSON).body(Map.of("username", "sam", "password", "sam-pass"))
                .when().post("/media/photos/users").then().statusCode(200);
        String pat = TestAuth.userToken("media", "photos", "pat", "pat-pass");
        byte[] avatar = randomBytes(4096, 3);
        as(pat).contentType("image/jpeg").body(avatar)
                .when().put("/media/photos/users/pat").then().statusCode(200)
                .body("entities[0].file-metadata.content-type", equalTo("image/jpeg"));
        as(pat).contentType("image/jpeg").body(avatar)
                .when().put("/media/photos/users/sam").then().statusCode(403);
        assertThat(as(pat).accept("image/jpeg").when().get("/media/photos/users/pat")
                .then().statusCode(200).extract().asByteArray()).isEqualTo(avatar);

        // 7. Deleting the entity deletes the stored object.
        as(mia).when().delete("/media/photos/pictures/sunset").then().statusCode(200);
        as(mia).accept("image/png").when().get("/media/photos/pictures/sunset").then().statusCode(404);
        assertThatThrownBy(() -> assets.get(UUID.fromString(appId), UUID.fromString(photoId)))
                .isInstanceOf(NotFoundException.class);
    }

    private static byte[] randomBytes(int size, long seed) {
        byte[] b = new byte[size];
        new Random(seed).nextBytes(b);
        return b;
    }

    private static String md5(byte[] data) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("MD5").digest(data));
    }
}
