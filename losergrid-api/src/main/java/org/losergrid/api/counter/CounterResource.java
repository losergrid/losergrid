package org.losergrid.api.counter;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.smallrye.common.annotation.RunOnVirtualThread;
import jakarta.inject.Inject;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.SortedMap;
import java.util.regex.Pattern;
import org.losergrid.api.auth.Access;
import org.losergrid.api.config.CqlStorage;
import org.losergrid.core.api.UsergridResponse;
import org.losergrid.core.exception.BadRequestException;
import org.losergrid.core.exception.NotFoundException;
import org.losergrid.core.model.Application;
import org.losergrid.storage.cql.CounterResolution;

/**
 * {@code GET /{org}/{app}/counters}: counter names, or counter values over a time range.
 *
 * <p>Without {@code counter} parameters the response lists the names in {@code data}. With one
 * or more {@code counter} parameters it returns {@code counters}, each with its {@code values}
 * as {@code {timestamp, value}} pairs for the requested {@code resolution} and time range.
 */
@Path("/{org}/{app}/counters")
@Produces(MediaType.APPLICATION_JSON)
@Access(Access.Level.APP_DATA)
@RunOnVirtualThread
public class CounterResource {

    /** Longest accepted counter name. */
    public static final int MAX_NAME_LENGTH = 128;

    private static final Pattern SEGMENT = Pattern.compile("[A-Za-z0-9_-]+");

    private final CqlStorage storage;
    private final ObjectMapper mapper;

    @Inject
    public CounterResource(CqlStorage storage, ObjectMapper mapper) {
        this.storage = storage;
        this.mapper = mapper;
    }

    @GET
    public Response get(
            @PathParam("org") String orgName,
            @PathParam("app") String appName,
            @QueryParam("counter") List<String> counterNames,
            @QueryParam("resolution") String resolution,
            @QueryParam("start_time") String startTime,
            @QueryParam("end_time") String endTime) {
        long started = System.currentTimeMillis();
        Application app = resolveApp(orgName, appName);

        if (counterNames == null || counterNames.isEmpty()) {
            UsergridResponse body = UsergridResponse.of(
                    "get", app.id().toString(), null, "/counters", List.of(), null, started)
                    .withData(storage.counters().listNames(app.id()));
            return Response.ok(body, MediaType.APPLICATION_JSON_TYPE).build();
        }

        CounterResolution res = CounterResolution.parse(resolution);
        long now = System.currentTimeMillis();
        long from = parseTime("start_time", startTime, 0L);
        long to = parseTime("end_time", endTime, now);

        Set<String> names = new LinkedHashSet<>();
        for (String raw : counterNames) {
            names.add(validateName(raw));
        }

        ArrayNode series = mapper.createArrayNode();
        for (String name : names) {
            SortedMap<Long, Long> buckets = storage.counters().read(app.id(), name, res, from, to);
            ObjectNode entry = series.addObject();
            entry.put("name", name);
            ArrayNode values = entry.putArray("values");
            for (Map.Entry<Long, Long> bucket : buckets.entrySet()) {
                ObjectNode point = values.addObject();
                point.put("timestamp", bucket.getKey());
                point.put("value", bucket.getValue());
            }
        }

        ObjectNode body = mapper.createObjectNode();
        body.put("action", "get");
        body.put("application", app.id().toString());
        body.put("path", "/counters");
        body.put("resolution", res.cqlValue());
        body.put("timestamp", now);
        body.put("duration", Math.max(0L, System.currentTimeMillis() - started));
        body.put("count", series.size());
        body.set("counters", series);
        return Response.ok(body, MediaType.APPLICATION_JSON_TYPE).build();
    }

    /**
     * Checks a counter name: one or more {@code .}-separated segments, each made of letters,
     * digits, {@code _} or {@code -}, at most {@value #MAX_NAME_LENGTH} characters in total.
     */
    static String validateName(String raw) {
        if (raw == null || raw.isEmpty()) {
            throw new BadRequestException("invalid_request", "Counter name must not be empty");
        }
        if (raw.length() > MAX_NAME_LENGTH) {
            throw new BadRequestException("invalid_request",
                    "Counter name must be at most " + MAX_NAME_LENGTH + " characters");
        }
        for (String segment : raw.split("\\.", -1)) {
            if (!SEGMENT.matcher(segment).matches()) {
                throw new BadRequestException("invalid_request",
                        "Counter name '" + raw + "' must use letters, digits, '_', '-' and '.' separators"
                                + " with no empty segments");
            }
        }
        return raw;
    }

    private static long parseTime(String param, String raw, long fallback) {
        if (raw == null || raw.isBlank()) {
            return fallback;
        }
        try {
            return Long.parseLong(raw.trim());
        } catch (NumberFormatException e) {
            throw new BadRequestException("invalid_request",
                    "'" + param + "' must be epoch milliseconds");
        }
    }

    private Application resolveApp(String orgName, String appName) {
        return storage.tenants().findApplication(orgName, appName)
                .orElseThrow(() -> new NotFoundException("application_not_found",
                        "Application '" + orgName + "/" + appName + "' not found"));
    }
}
