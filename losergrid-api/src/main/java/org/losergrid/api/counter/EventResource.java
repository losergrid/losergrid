package org.losergrid.api.counter;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.smallrye.common.annotation.RunOnVirtualThread;
import jakarta.inject.Inject;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.losergrid.api.auth.Access;
import org.losergrid.api.config.CqlStorage;
import org.losergrid.core.api.UsergridResponse;
import org.losergrid.core.exception.BadRequestException;
import org.losergrid.core.exception.NotFoundException;
import org.losergrid.core.model.Application;

/**
 * {@code POST /{org}/{app}/events}: increments application counters.
 *
 * <p>Body: {@code {"timestamp": <epoch millis, optional>, "counters": {"name": <integer delta>}}}.
 * Each counter is added to its bucket in every resolution. Usergrid also stores an event entity;
 * this endpoint does not.
 */
@Path("/{org}/{app}/events")
@Produces(MediaType.APPLICATION_JSON)
@Consumes(MediaType.APPLICATION_JSON)
@Access(Access.Level.APP_DATA)
@RunOnVirtualThread
public class EventResource {

    private final CqlStorage storage;

    @Inject
    public EventResource(CqlStorage storage) {
        this.storage = storage;
    }

    @POST
    public UsergridResponse post(
            @PathParam("org") String orgName,
            @PathParam("app") String appName,
            JsonNode body) {
        long started = System.currentTimeMillis();
        Application app = storage.tenants().findApplication(orgName, appName)
                .orElseThrow(() -> new NotFoundException("application_not_found",
                        "Application '" + orgName + "/" + appName + "' not found"));

        if (!(body instanceof ObjectNode event)) {
            throw new BadRequestException("invalid_request", "Request body must be a JSON object");
        }
        long timestamp = started;
        JsonNode ts = event.get("timestamp");
        if (ts != null && !ts.isNull()) {
            timestamp = requireLong(ts, "timestamp");
        }
        JsonNode counters = event.get("counters");
        if (counters == null || !counters.isObject() || counters.isEmpty()) {
            throw new BadRequestException("invalid_request",
                    "'counters' must be a non-empty JSON object of counter name to integer delta");
        }

        // Validate everything before writing anything.
        Map<String, Long> deltas = new LinkedHashMap<>();
        Iterator<Map.Entry<String, JsonNode>> fields = counters.fields();
        while (fields.hasNext()) {
            Map.Entry<String, JsonNode> field = fields.next();
            String name = CounterResource.validateName(field.getKey());
            deltas.put(name, requireLong(field.getValue(), "counter '" + name + "'"));
        }

        for (Map.Entry<String, Long> delta : deltas.entrySet()) {
            storage.counters().increment(app.id(), delta.getKey(), delta.getValue(), timestamp);
        }

        return UsergridResponse.of(
                "post",
                app.id().toString(),
                null,
                "/events",
                List.of(),
                null,
                started).withData(deltas);
    }

    private static long requireLong(JsonNode node, String what) {
        if (node == null || !node.isIntegralNumber() || !node.canConvertToLong()) {
            throw new BadRequestException("invalid_request", what + " must be an integer");
        }
        return node.asLong();
    }
}
