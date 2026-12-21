package org.losergrid.api.health;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.eclipse.microprofile.health.HealthCheck;
import org.eclipse.microprofile.health.HealthCheckResponse;
import org.eclipse.microprofile.health.HealthCheckResponseBuilder;
import org.eclipse.microprofile.health.Readiness;
import org.losergrid.api.config.IndexingPipeline;
import org.losergrid.search.SearchBackend;
import org.losergrid.search.SearchHealth;

@Readiness
@ApplicationScoped
public class SearchHealthCheck implements HealthCheck {

    private final IndexingPipeline pipeline;

    @Inject
    public SearchHealthCheck(IndexingPipeline pipeline) {
        this.pipeline = pipeline;
    }

    @Override
    public HealthCheckResponse call() {
        HealthCheckResponseBuilder builder = HealthCheckResponse.named("search");
        SearchBackend backend = pipeline.searchBackend();
        if (!pipeline.isSearchEnabled() || backend == null) {
            return builder.up().withData("status", "disabled").build();
        }
        SearchHealth health = backend.health();
        builder.withData("backend", health.backend());
        health.details().forEach(builder::withData);
        return health.up() ? builder.up().build() : builder.down().build();
    }
}
