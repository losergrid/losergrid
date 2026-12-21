package org.losergrid.indexer;

import static org.assertj.core.api.Assertions.assertThat;

import io.micrometer.core.instrument.DistributionSummary;
import io.nats.client.impl.Headers;
import io.opentelemetry.api.OpenTelemetry;
import io.opentelemetry.api.trace.SpanKind;
import org.junit.jupiter.api.Test;

class TelemetryTest {

    @Test
    void lagIsDifferenceAndNeverNegative() {
        assertThat(Telemetry.lagMillis(1_000, 1_250)).isEqualTo(250);
        assertThat(Telemetry.lagMillis(2_000, 1_000)).isZero();
    }

    @Test
    void unknownWriteTimeYieldsMinusOne() {
        assertThat(Telemetry.lagMillis(0, 1_000)).isEqualTo(-1);
        assertThat(Telemetry.lagMillis(-5, 1_000)).isEqualTo(-1);
    }

    @Test
    void recordsLagIndexedAndFailures() {
        Telemetry t = Telemetry.noop();
        t.recordLag(40);
        t.recordLag(-1);
        t.documentsIndexed(3);
        t.documentsIndexed(0);
        t.indexingFailure();

        DistributionSummary lag = t.registry().get(Telemetry.INDEXER_LAG).summary();
        assertThat(lag.count()).isEqualTo(1);
        assertThat(lag.totalAmount()).isEqualTo(40.0);
        assertThat(t.registry().get(Telemetry.INDEXER_INDEXED).counter().count()).isEqualTo(3.0);
        assertThat(t.registry().get(Telemetry.INDEXER_FAILURES).counter().count()).isEqualTo(1.0);
    }

    @Test
    void timedOpTagsOutcomeAndExtraTags() {
        Telemetry t = Telemetry.noop();
        try (Telemetry.Op op = t.timedOp("x", Telemetry.SEARCH_QUERY, SpanKind.CLIENT, "backend", "solr")) {
            assertThat(op.span()).isNotNull();
        }
        try (Telemetry.Op op = t.timedOp("x", Telemetry.SEARCH_QUERY, SpanKind.CLIENT, "backend", "solr")) {
            op.fail(new IllegalStateException("boom"));
        }
        assertThat(t.registry().get(Telemetry.SEARCH_QUERY)
                .tag("backend", "solr").tag("outcome", "success").timer().count()).isEqualTo(1);
        assertThat(t.registry().get(Telemetry.SEARCH_QUERY)
                .tag("backend", "solr").tag("outcome", "error").timer().count()).isEqualTo(1);
    }

    @Test
    void timestampHeaderRoundTrips() {
        Headers headers = TraceHeaders.outgoing(OpenTelemetry.noop(), 12_345L);
        assertThat(TraceHeaders.timestamp(headers)).isEqualTo(12_345L);
        assertThat(TraceHeaders.timestamp(null)).isZero();
        assertThat(TraceHeaders.timestamp(new Headers())).isZero();
        assertThat(TraceHeaders.timestamp(new Headers().put(TraceHeaders.EVENT_TIMESTAMP, "junk"))).isZero();
    }
}
