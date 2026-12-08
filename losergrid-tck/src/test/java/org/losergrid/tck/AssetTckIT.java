package org.losergrid.tck;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.notNullValue;

import io.restassured.http.ContentType;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Random;
import org.junit.jupiter.api.Test;

/** Binary assets stored in S3 (RustFS) with file-metadata on the entity. */
class AssetTckIT extends TckSupport {

    @Test
    void binaryAttachmentRoundTrip() throws Exception {
        Tenant t = newTenant("assets");
        String token = t.adminToken();
        as(token).contentType(ContentType.JSON).body(Map.of("name", "report", "year", 2026))
                .when().post(t.path("/documents")).then().statusCode(200);

        byte[] pdf = new byte[1_500_000];
        new Random(42).nextBytes(pdf);
        String md5 = HexFormat.of().formatHex(MessageDigest.getInstance("MD5").digest(pdf));

        as(token).contentType("application/pdf").body(pdf)
                .when().put(t.path("/documents/report"))
                .then().statusCode(200)
                .body("entities[0].name", equalTo("report"))
                .body("entities[0].year", equalTo(2026))
                .body("entities[0].file-metadata.content-type", equalTo("application/pdf"))
                .body("entities[0].file-metadata.content-length", equalTo(pdf.length))
                .body("entities[0].file-metadata.checksum", equalTo(md5))
                .body("entities[0].file-metadata.etag", notNullValue());

        as(token).when().get(t.path("/documents/report")).then().statusCode(200)
                .contentType(ContentType.JSON)
                .body("entities[0].file-metadata.checksum", equalTo(md5));
        byte[] back = as(token).accept("application/pdf").when().get(t.path("/documents/report"))
                .then().statusCode(200).contentType("application/pdf").extract().asByteArray();
        assertThat(back).isEqualTo(pdf);
        byte[] download = as(token).queryParam("download", true).when().get(t.path("/documents/report"))
                .then().statusCode(200).extract().asByteArray();
        assertThat(download).isEqualTo(pdf);

        // The entity stays queryable through Solr after the upload.
        eventually(Duration.ofSeconds(15), () -> {
            List<String> names = as(token).queryParam("ql", "year = 2026")
                    .when().get(t.path("/documents")).then().statusCode(200).extract().path("entities.name");
            assertThat(names).containsExactly("report");
        });

        anonymous().accept("application/pdf").when().get(t.path("/documents/report")).then().statusCode(401);
        anonymous().contentType("application/pdf").body(new byte[] {1})
                .when().put(t.path("/documents/report")).then().statusCode(401);

        as(token).when().delete(t.path("/documents/report")).then().statusCode(200);
        as(token).accept("application/pdf").when().get(t.path("/documents/report")).then().statusCode(404);
    }
}
