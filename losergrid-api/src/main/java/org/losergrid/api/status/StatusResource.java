package org.losergrid.api.status;

import jakarta.ws.rs.GET;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;
import java.lang.management.ManagementFactory;
import org.eclipse.microprofile.config.inject.ConfigProperty;
import org.losergrid.api.auth.Access;

/**
 * Usergrid-style {@code GET /status} endpoint.
 *
 * <p>Liveness and readiness for orchestration live separately under {@code /q/health}.
 */
@Path("/status")
@Access(Access.Level.PUBLIC)
public class StatusResource {

    @ConfigProperty(name = "quarkus.application.version", defaultValue = "unknown")
    String version;

    public record Status(String status, String version, long started, long uptime, long timestamp) {
    }

    @GET
    @Produces(MediaType.APPLICATION_JSON)
    public Status status() {
        long now = System.currentTimeMillis();
        long started = ManagementFactory.getRuntimeMXBean().getStartTime();
        return new Status("ok", version, started, now - started, now);
    }
}
