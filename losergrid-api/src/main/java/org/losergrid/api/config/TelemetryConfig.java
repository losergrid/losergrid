package org.losergrid.api.config;

import io.micrometer.core.instrument.Meter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.config.MeterFilter;
import io.micrometer.core.instrument.distribution.DistributionStatisticConfig;
import io.opentelemetry.api.OpenTelemetry;
import jakarta.enterprise.inject.Produces;
import jakarta.inject.Singleton;
import java.time.Duration;
import org.losergrid.indexer.Telemetry;

/** Wires the shared {@link Telemetry} facade and histogram settings for HTTP server metrics. */
public class TelemetryConfig {

    @Produces
    @Singleton
    Telemetry telemetry(MeterRegistry registry, OpenTelemetry openTelemetry) {
        return new Telemetry(registry, openTelemetry);
    }

    /**
     * Publishes histogram buckets for HTTP server request latency so Prometheus can compute
     * aggregable p50/p99 with {@code histogram_quantile}. Bounded to keep the series count small.
     */
    @Produces
    @Singleton
    MeterFilter httpServerHistogram() {
        return new MeterFilter() {
            @Override
            public DistributionStatisticConfig configure(Meter.Id id, DistributionStatisticConfig config) {
                if (id.getName().equals("http.server.requests")) {
                    return DistributionStatisticConfig.builder()
                            .percentilesHistogram(true)
                            .minimumExpectedValue((double) Duration.ofMillis(1).toNanos())
                            .maximumExpectedValue((double) Duration.ofSeconds(30).toNanos())
                            .build()
                            .merge(config);
                }
                return config;
            }
        };
    }
}
