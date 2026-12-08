package org.losergrid.api.health;

import com.datastax.oss.driver.api.core.cql.Row;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.eclipse.microprofile.health.HealthCheck;
import org.eclipse.microprofile.health.HealthCheckResponse;
import org.eclipse.microprofile.health.HealthCheckResponseBuilder;
import org.eclipse.microprofile.health.Readiness;
import org.losergrid.api.config.CqlStorage;

@Readiness
@ApplicationScoped
public class CassandraHealthCheck implements HealthCheck {

    private final CqlStorage storage;

    @Inject
    public CassandraHealthCheck(CqlStorage storage) {
        this.storage = storage;
    }

    @Override
    public HealthCheckResponse call() {
        HealthCheckResponseBuilder builder = HealthCheckResponse.named("cassandra");
        if (!storage.isEnabled()) {
            return builder.up().withData("status", "disabled").build();
        }
        try {
            Row row = storage.session().execute("SELECT release_version FROM system.local").one();
            String release = row != null ? row.getString("release_version") : "unknown";
            return builder.up()
                    .withData("release_version", release)
                    .withData("keyspace", storage.keyspace())
                    .build();
        } catch (Exception e) {
            return builder.down().withData("error", e.getMessage()).build();
        }
    }
}
