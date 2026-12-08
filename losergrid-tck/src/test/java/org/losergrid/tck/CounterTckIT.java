package org.losergrid.tck;

import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.hasItems;
import static org.hamcrest.Matchers.hasSize;

import io.restassured.http.ContentType;
import java.time.Instant;
import java.util.Map;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** Counters: {@code POST /events} increments, {@code GET /counters} lists and reads buckets. */
class CounterTckIT extends TckSupport {

    private static Tenant t;

    @BeforeAll
    static void tenant() {
        t = newTenant("counters");
    }

    @Test
    void eventsIncrementCountersAcrossResolutions() {
        String token = t.adminToken();
        long jan1 = Instant.parse("2026-01-10T08:00:00Z").toEpochMilli();
        long jan10 = Instant.parse("2026-01-10T00:00:00Z").toEpochMilli();
        long jan11 = Instant.parse("2026-01-11T00:00:00Z").toEpochMilli();

        as(token).contentType(ContentType.JSON)
                .body(Map.of("timestamp", jan1, "counters", Map.of("logins", 1, "purchases", 4)))
                .when().post(t.path("/events"))
                .then().statusCode(200)
                .body("action", equalTo("post"))
                .body("data.logins", equalTo(1));
        as(token).contentType(ContentType.JSON)
                .body(Map.of("timestamp", jan1 + 3_600_000L, "counters", Map.of("logins", 2)))
                .when().post(t.path("/events")).then().statusCode(200);
        as(token).contentType(ContentType.JSON)
                .body(Map.of("timestamp", jan11, "counters", Map.of("logins", 7)))
                .when().post(t.path("/events")).then().statusCode(200);

        as(token).when().get(t.path("/counters")).then().statusCode(200)
                .body("action", equalTo("get"))
                .body("data", hasItems("logins", "purchases"));

        as(token).queryParam("counter", "logins").queryParam("resolution", "day")
                .queryParam("start_time", jan10).queryParam("end_time", jan11)
                .when().get(t.path("/counters")).then().statusCode(200)
                .body("counters", hasSize(1))
                .body("counters[0].name", equalTo("logins"))
                .body("counters[0].values", hasSize(2))
                .body("counters[0].values[0].timestamp", equalTo(jan10))
                .body("counters[0].values[0].value", equalTo(3))
                .body("counters[0].values[1].timestamp", equalTo(jan11))
                .body("counters[0].values[1].value", equalTo(7));

        as(token).queryParam("counter", "logins").queryParam("resolution", "hour")
                .queryParam("start_time", jan1).queryParam("end_time", jan1 + 3_600_000L)
                .when().get(t.path("/counters")).then().statusCode(200)
                .body("counters[0].values", hasSize(2))
                .body("counters[0].values[0].value", equalTo(1))
                .body("counters[0].values[1].value", equalTo(2));

        // Default resolution is all: one bucket holding the running total.
        as(token).queryParam("counter", "purchases").when().get(t.path("/counters")).then().statusCode(200)
                .body("counters[0].values", hasSize(1))
                .body("counters[0].values[0].timestamp", equalTo(0))
                .body("counters[0].values[0].value", equalTo(4));
    }

    @Test
    void counterValidationAndNotFound() {
        String token = t.adminToken();
        as(token).contentType(ContentType.JSON).body(Map.of("counters", Map.of("bad name", 1)))
                .when().post(t.path("/events")).then().statusCode(400)
                .body("error", equalTo("invalid_request"));
        as(token).contentType(ContentType.JSON).body(Map.of("counters", Map.of("ratio", 0.5)))
                .when().post(t.path("/events")).then().statusCode(400);
        as(token).contentType(ContentType.JSON).body(Map.of("counters", Map.of()))
                .when().post(t.path("/events")).then().statusCode(400);
        as(token).contentType(ContentType.JSON).body(Map.of("timestamp", 5))
                .when().post(t.path("/events")).then().statusCode(400);
        as(token).contentType(ContentType.JSON).body(Map.of("counters", Map.of("ok", 1)))
                .when().post("/" + t.org() + "/nope/events").then().statusCode(404)
                .body("error", equalTo("application_not_found"));
        as(token).when().get(t.path("/counters?counter=logins&resolution=week")).then().statusCode(400);
        // An unused counter name reads as an empty series.
        as(token).queryParam("counter", "never-used").when().get(t.path("/counters")).then().statusCode(200)
                .body("counters[0].values", hasSize(0));
    }

    @Test
    void countersAreIsolatedPerApplicationAndCollectionsStillWork() {
        String token = t.adminToken();
        as(token).contentType(ContentType.JSON).body(Map.of("counters", Map.of("visits", 9)))
                .when().post(t.path("/events")).then().statusCode(200);

        Tenant other = newTenant("counters-other");
        as(other.adminToken()).when().get(other.path("/counters")).then().statusCode(200)
                .body("data", hasSize(0));

        // A normal collection under the same app is unaffected by the counters routes.
        as(token).contentType(ContentType.JSON).body(Map.of("name", "Widget"))
                .when().post(t.path("/gadgets")).then().statusCode(200);
        as(token).when().get(t.path("/gadgets")).then().statusCode(200)
                .body("count", equalTo(1));
        as(token).when().get(t.path("/counters")).then().statusCode(200)
                .body("data", hasItem("visits"));
    }
}
