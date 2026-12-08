package org.losergrid.tck;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.greaterThan;
import static org.hamcrest.Matchers.notNullValue;
import static org.hamcrest.Matchers.nullValue;

import io.restassured.http.ContentType;
import io.restassured.response.Response;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** Entity CRUD, the response envelope, unique keys, batches and collection paging. */
class EntityCrudTckIT extends TckSupport {

    private static Tenant t;

    @BeforeAll
    static void tenant() {
        t = newTenant("crud");
    }

    @Test
    void crudWithUsergridEnvelope() {
        String token = t.adminToken();
        String id = as(token).contentType(ContentType.JSON)
                .body(Map.of("name", "ThaiVilla", "cuisine", "thai", "rating", 4.8,
                        "address", Map.of("city", "Raleigh"),
                        "uuid", "ignored", "type", "ignored", "created", 1))
                .when().post(t.path("/restaurants"))
                .then().statusCode(200)
                .body("action", equalTo("post"))
                .body("application", equalTo(t.appId()))
                .body("path", equalTo("/restaurants"))
                .body("count", equalTo(1))
                .body("timestamp", greaterThan(0L))
                .body("duration", notNullValue())
                .body("entities[0].uuid", notNullValue())
                .body("entities[0].type", equalTo("restaurant"))
                .body("entities[0].created", greaterThan(1L))
                .body("entities[0].modified", greaterThan(0L))
                .body("entities[0].address.city", equalTo("Raleigh"))
                .extract().path("entities[0].uuid");
        assertThat(id).isNotEqualTo("ignored");

        as(token).when().get(t.path("/restaurants/" + id)).then().statusCode(200)
                .body("action", equalTo("get"))
                .body("entities[0].metadata.path", equalTo("/restaurants/" + id));
        as(token).when().get(t.path("/restaurants/THAIVILLA")).then().statusCode(200)
                .body("entities[0].uuid", equalTo(id));

        as(token).contentType(ContentType.JSON).body("{\"rating\": 4.9, \"cuisine\": null}")
                .when().put(t.path("/restaurants/thaivilla"))
                .then().statusCode(200)
                .body("action", equalTo("put"))
                .body("entities[0].rating", equalTo(4.9f))
                .body("entities[0].cuisine", nullValue())
                .body("entities[0].name", equalTo("ThaiVilla"));

        as(token).when().delete(t.path("/restaurants/" + id)).then().statusCode(200)
                .body("action", equalTo("delete"))
                .body("entities[0].uuid", equalTo(id));
        as(token).when().get(t.path("/restaurants/" + id)).then().statusCode(404)
                .body("error", equalTo("entity_not_found"))
                .body("error_description", notNullValue());
        as(token).when().get("/" + t.org() + "/nope/restaurants").then().statusCode(404)
                .body("error", equalTo("application_not_found"));
    }

    @Test
    void uniqueKeysPerCollection() {
        String token = t.adminToken();
        as(token).contentType(ContentType.JSON).body(Map.of("name", "dup"))
                .when().post(t.path("/things")).then().statusCode(200);
        as(token).contentType(ContentType.JSON).body(Map.of("name", "DUP"))
                .when().post(t.path("/things")).then().statusCode(409)
                .body("error", equalTo("entity_unique_property_exists"));
        as(token).contentType(ContentType.JSON).body(Map.of("name", "dup"))
                .when().post(t.path("/others")).then().statusCode(200);

        as(token).contentType(ContentType.JSON)
                .body(Map.of("username", "kim", "email", "Kim@Example.com", "password", "kim-pw"))
                .when().post(t.path("/users")).then().statusCode(200)
                .body("entities[0].type", equalTo("user"));
        as(token).contentType(ContentType.JSON).body(Map.of("username", "kim2", "email", "kim@example.com"))
                .when().post(t.path("/users")).then().statusCode(409);
        as(token).when().get(t.path("/users/kim@example.com")).then().statusCode(200)
                .body("entities[0].username", equalTo("kim"));
    }

    @Test
    void batchCreateAndCursorPaging() {
        String token = t.adminToken();
        List<Map<String, Object>> batch = new ArrayList<>();
        for (int i = 0; i < 23; i++) {
            batch.add(Map.of("name", "widget-" + i, "index", i));
        }
        as(token).contentType(ContentType.JSON).body(batch)
                .when().post(t.path("/widgets")).then().statusCode(200).body("count", equalTo(23));

        Set<String> seen = new HashSet<>();
        String cursor = null;
        int pages = 0;
        do {
            var req = as(token).queryParam("limit", 5);
            if (cursor != null) {
                req = req.queryParam("cursor", cursor);
            }
            Response page = req.when().get(t.path("/widgets")).then().statusCode(200).extract().response();
            List<String> ids = page.path("entities.uuid");
            assertThat(ids).hasSizeLessThanOrEqualTo(5);
            seen.addAll(ids);
            cursor = page.path("cursor");
            pages++;
        } while (cursor != null && pages < 20);
        assertThat(seen).hasSize(23);

        as(token).queryParam("limit", 0).when().get(t.path("/widgets")).then().statusCode(400);
        as(token).contentType(ContentType.JSON).body("[]").when().post(t.path("/widgets")).then().statusCode(400);
    }

    @Test
    void applicationMetadataListsCollections() {
        Tenant mt = newTenant("meta");
        String token = mt.adminToken();
        for (String name : new String[] {"A", "B"}) {
            as(token).contentType(ContentType.JSON).body(Map.of("name", name))
                    .when().post(mt.path("/gadgets")).then().statusCode(200);
        }

        anonymous().when().get(mt.path("")).then().statusCode(401);
        as(token).when().get(mt.path("")).then().statusCode(200)
                .body("action", equalTo("get"))
                .body("application", equalTo(mt.appId()))
                .body("path", equalTo("/"))
                .body("count", equalTo(1))
                .body("entities[0].uuid", equalTo(mt.appId()))
                .body("entities[0].type", equalTo("application"))
                .body("entities[0].name", equalTo(mt.org() + "/" + mt.app()))
                .body("entities[0].metadata.collections.gadgets.name", equalTo("gadgets"))
                .body("entities[0].metadata.collections.gadgets.title", equalTo("Gadgets"))
                .body("entities[0].metadata.collections.gadgets.type", equalTo("gadget"))
                .body("entities[0].metadata.collections.gadgets.count", equalTo(2));
    }
}
