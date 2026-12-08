package org.losergrid.api;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.hasSize;
import static org.losergrid.api.TestAuth.as;

import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.TestProfile;
import io.restassured.http.ContentType;
import java.time.Instant;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** Phase 6 counters: {@code POST /events}, {@code GET /counters}, and routing beside collections. */
@QuarkusTest
@TestProfile(AuthTestProfile.class)
class Phase6CountersIT {

    private static final long MAY_1 = Instant.parse("2026-05-01T00:00:00Z").toEpochMilli();
    private static final long MAY_1_NOON = Instant.parse("2026-05-01T12:00:00Z").toEpochMilli();
    private static final long MAY_2_NOON = Instant.parse("2026-05-02T12:00:00Z").toEpochMilli();

    @Test
    void eventsIncrementCountersAndCountersReadBack() {
        String su = TestAuth.superuserToken();
        as(su).contentType(ContentType.JSON)
                .body(Map.of("organization", "cntorg", "username", "cora", "password", "cora-pass"))
                .when().post("/management/organizations").then().statusCode(200);
        String cora = TestAuth.adminToken("cora", "cora-pass");
        as(cora).contentType(ContentType.JSON).body(Map.of("name", "shop"))
                .when().post("/management/orgs/cntorg/apps").then().statusCode(200);

        // Event at noon on May 1, then two more: two on May 1 and one on May 2.
        as(cora).contentType(ContentType.JSON)
                .body(Map.of("timestamp", MAY_1_NOON, "counters", Map.of("pageviews", 2, "signups", 1)))
                .when().post("/cntorg/shop/events")
                .then().statusCode(200)
                .body("action", equalTo("post"))
                .body("path", equalTo("/events"))
                .body("data.pageviews", equalTo(2))
                .body("data.signups", equalTo(1));
        as(cora).contentType(ContentType.JSON)
                .body(Map.of("timestamp", MAY_1_NOON + 60_000L, "counters", Map.of("pageviews", 3)))
                .when().post("/cntorg/shop/events").then().statusCode(200);
        as(cora).contentType(ContentType.JSON)
                .body(Map.of("timestamp", MAY_2_NOON, "counters", Map.of("pageviews", -1)))
                .when().post("/cntorg/shop/events").then().statusCode(200);
        // Timestamp omitted: lands in "now", so it is not in the May window below.
        as(cora).contentType(ContentType.JSON).body(Map.of("counters", Map.of("pageviews", 10)))
                .when().post("/cntorg/shop/events").then().statusCode(200);

        // Names, sorted.
        as(cora).when().get("/cntorg/shop/counters").then().statusCode(200)
                .body("action", equalTo("get"))
                .body("path", equalTo("/counters"))
                .body("data", contains("pageviews", "signups"));

        // Daily values over May 1 and 2: 2+3 on May 1, -1 on May 2.
        as(cora).queryParam("counter", "pageviews").queryParam("resolution", "day")
                .queryParam("start_time", MAY_1).queryParam("end_time", MAY_2_NOON)
                .when().get("/cntorg/shop/counters")
                .then().statusCode(200)
                .body("action", equalTo("get"))
                .body("counters", hasSize(1))
                .body("counters[0].name", equalTo("pageviews"))
                .body("counters[0].values", hasSize(2))
                .body("counters[0].values[0].timestamp", equalTo(MAY_1))
                .body("counters[0].values[0].value", equalTo(5))
                .body("counters[0].values[1].timestamp", equalTo(MAY_1 + 86_400_000L))
                .body("counters[0].values[1].value", equalTo(-1));

        // Several counters, default resolution (all): one bucket each, with the total.
        as(cora).queryParam("counter", "pageviews").queryParam("counter", "signups")
                .queryParam("start_time", MAY_1).queryParam("end_time", MAY_2_NOON)
                .when().get("/cntorg/shop/counters")
                .then().statusCode(200)
                .body("counters", hasSize(2))
                .body("counters[1].name", equalTo("signups"))
                .body("counters[1].values[0].value", equalTo(1));

        // Bad input is rejected before anything is written.
        as(cora).contentType(ContentType.JSON).body(Map.of("counters", Map.of("bad name", 1, "ok", 1)))
                .when().post("/cntorg/shop/events").then().statusCode(400)
                .body("error", equalTo("invalid_request"));
        as(cora).contentType(ContentType.JSON).body(Map.of("counters", Map.of("ok", 1.5)))
                .when().post("/cntorg/shop/events").then().statusCode(400);
        as(cora).contentType(ContentType.JSON).body(Map.of("counters", Map.of("ok", "3")))
                .when().post("/cntorg/shop/events").then().statusCode(400);
        as(cora).contentType(ContentType.JSON).body(Map.of("counters", Map.of()))
                .when().post("/cntorg/shop/events").then().statusCode(400);
        as(cora).contentType(ContentType.JSON).body(Map.of("timestamp", "yesterday", "counters", Map.of("ok", 1)))
                .when().post("/cntorg/shop/events").then().statusCode(400);
        as(cora).contentType(ContentType.JSON).body(Map.of("timestamp", MAY_1))
                .when().post("/cntorg/shop/events").then().statusCode(400);
        as(cora).contentType(ContentType.JSON).body(Map.of("counters", Map.of("a..b", 1)))
                .when().post("/cntorg/shop/events").then().statusCode(400);
        as(cora).contentType(ContentType.JSON).body(Map.of("counters", Map.of("x".repeat(129), 1)))
                .when().post("/cntorg/shop/events").then().statusCode(400);
        as(cora).when().get("/cntorg/shop/counters?counter=pageviews&resolution=week")
                .then().statusCode(400);
        as(cora).when().get("/cntorg/shop/counters?counter=pageviews&start_time=soon")
                .then().statusCode(400);
        as(cora).when().get("/cntorg/shop/counters?counter=bad%20name")
                .then().statusCode(400);
        as(cora).when().get("/cntorg/shop/counters?counter=pageviews&start_time=" + MAY_2_NOON
                        + "&end_time=" + MAY_1)
                .then().statusCode(400);
        as(cora).when().get("/cntorg/shop/counters").then().statusCode(200).body("data", contains("pageviews", "signups"));

        // Counter names with dots are allowed.
        as(cora).contentType(ContentType.JSON).body(Map.of("timestamp", MAY_1, "counters", Map.of("api.v1.calls", 4)))
                .when().post("/cntorg/shop/events").then().statusCode(200);
        as(cora).when().get("/cntorg/shop/counters").then().statusCode(200)
                .body("data", contains("api.v1.calls", "pageviews", "signups"));

        // Normal collections still route to EntityResource.
        as(cora).contentType(ContentType.JSON).body(Map.of("name", "ThaiVilla"))
                .when().post("/cntorg/shop/restaurants").then().statusCode(200)
                .body("entities[0].type", equalTo("restaurant"));
        as(cora).when().get("/cntorg/shop/restaurants").then().statusCode(200).body("count", equalTo(1));
        as(cora).when().get("/cntorg/shop/restaurants/thaivilla").then().statusCode(200)
                .body("entities[0].name", equalTo("ThaiVilla"));
        as(cora).when().get("/cntorg/shop").then().statusCode(200).body("action", equalTo("get"));

        // Auth: an anonymous caller and a plain app user cannot post events. A plain app user can read.
        given().contentType(ContentType.JSON).body(Map.of("counters", Map.of("pageviews", 1)))
                .when().post("/cntorg/shop/events").then().statusCode(401);
        as(cora).contentType(ContentType.JSON)
                .body(Map.of("username", "ula", "password", "ula-pass"))
                .when().post("/cntorg/shop/users").then().statusCode(200);
        String ula = TestAuth.userToken("cntorg", "shop", "ula", "ula-pass");
        as(ula).contentType(ContentType.JSON).body(Map.of("counters", Map.of("pageviews", 1)))
                .when().post("/cntorg/shop/events").then().statusCode(403);
        as(ula).when().get("/cntorg/shop/counters").then().statusCode(200)
                .body("data", contains("api.v1.calls", "pageviews", "signups"));
    }
}
