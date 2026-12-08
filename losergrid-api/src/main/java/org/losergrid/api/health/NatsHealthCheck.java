package org.losergrid.api.health;

import io.nats.client.Connection;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.eclipse.microprofile.health.HealthCheck;
import org.eclipse.microprofile.health.HealthCheckResponse;
import org.eclipse.microprofile.health.HealthCheckResponseBuilder;
import org.eclipse.microprofile.health.Readiness;
import org.losergrid.api.config.IndexingPipeline;

@Readiness
@ApplicationScoped
public class NatsHealthCheck implements HealthCheck {

    private final IndexingPipeline pipeline;

    @Inject
    public NatsHealthCheck(IndexingPipeline pipeline) {
        this.pipeline = pipeline;
    }

    @Override
    public HealthCheckResponse call() {
        HealthCheckResponseBuilder builder = HealthCheckResponse.named("nats");
        if (!pipeline.isNatsEnabled() || pipeline.natsConnection() == null) {
            return builder.up().withData("status", "disabled").build();
        }
        Connection.Status status = pipeline.natsConnection().getStatus();
        if (status == Connection.Status.CONNECTED) {
            return builder.up().withData("status", status.name()).build();
        }
        return builder.down().withData("status", status.name()).build();
    }
}
