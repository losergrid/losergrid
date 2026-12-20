package org.losergrid.indexer;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.DistributionSummary;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import io.opentelemetry.api.OpenTelemetry;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.SpanBuilder;
import io.opentelemetry.api.trace.SpanKind;
import io.opentelemetry.api.trace.StatusCode;
import io.opentelemetry.api.trace.Tracer;
import io.opentelemetry.context.Scope;
import java.time.Duration;
import java.util.Objects;
import java.util.concurrent.TimeUnit;

/**
 * Metrics (Micrometer) and tracing (OpenTelemetry) facade shared by the API and the indexer.
 *
 * <p>Metric names are part of the operational contract (dashboards, alerts); see the README.
 * Tags are deliberately limited to low-cardinality values: never put org, app, collection or
 * entity identifiers in them.
 */
public final class Telemetry {

    /** Time from entity write to search indexing, in milliseconds. */
    public static final String INDEXER_LAG = "losergrid.indexer.lag.ms";
    /** Entities (documents) the indexer wrote to or removed from the search index. */
    public static final String INDEXER_INDEXED = "losergrid.indexer.documents.indexed";
    /** Indexer batches or events that failed (retry, dead-letter or poison message). */
    public static final String INDEXER_FAILURES = "losergrid.indexer.failures";
    /** Latency of search queries issued by the API query path; tags {@code backend}, {@code outcome}. */
    public static final String SEARCH_QUERY = "losergrid.search.query";
    /** Latency of NATS JetStream publishes; tag {@code outcome}. */
    public static final String NATS_PUBLISH = "losergrid.nats.publish";

    /** Activity fan-out events written to feeds and acknowledged. */
    public static final String ACTIVITY_DELIVERED = "losergrid.activity.fanout.delivered";
    /** Fan-out attempts that failed (each retry counts) or whose payload was unreadable. */
    public static final String ACTIVITY_FAILED = "losergrid.activity.fanout.failed";
    /** Fan-out events moved to the DLQ stream and terminated. */
    public static final String ACTIVITY_DEAD_LETTERED = "losergrid.activity.fanout.dead.lettered";
    /** Failed attempts to publish a fan-out event to the DLQ stream (the event is kept for redelivery). */
    public static final String ACTIVITY_DLQ_PUBLISH_FAILURES = "losergrid.activity.fanout.dlq.publish.failures";
    /** Fan-out events published but not yet acknowledged (pending plus in flight); a gauge. */
    public static final String ACTIVITY_PENDING = "losergrid.activity.fanout.pending";
    /** API-side fan-out fallback after the NATS publish failed; tag {@code outcome}. */
    public static final String ACTIVITY_INLINE = "losergrid.activity.fanout.inline";

    private static final String INSTRUMENTATION = "org.losergrid";

    private final MeterRegistry registry;
    private final Tracer tracer;
    private final OpenTelemetry openTelemetry;
    private final DistributionSummary lag;
    private final Counter indexed;
    private final Counter failures;

    public Telemetry(MeterRegistry registry, OpenTelemetry openTelemetry) {
        this.registry = Objects.requireNonNull(registry, "registry");
        this.openTelemetry = Objects.requireNonNull(openTelemetry, "openTelemetry");
        this.tracer = openTelemetry.getTracer(INSTRUMENTATION);
        this.lag = DistributionSummary.builder(INDEXER_LAG)
                .description("Time from entity write to search indexing")
                .publishPercentileHistogram()
                .minimumExpectedValue(1.0)
                .maximumExpectedValue((double) Duration.ofMinutes(10).toMillis())
                .register(registry);
        this.indexed = Counter.builder(INDEXER_INDEXED)
                .description("Entities written to or removed from the search index by the indexer")
                .register(registry);
        this.failures = Counter.builder(INDEXER_FAILURES)
                .description("Indexing events or batches that failed")
                .register(registry);
    }

    /** A facade that records into a private registry and creates no-op spans (for tests and tools). */
    public static Telemetry noop() {
        return new Telemetry(new SimpleMeterRegistry(), OpenTelemetry.noop());
    }

    public MeterRegistry registry() {
        return registry;
    }

    public OpenTelemetry openTelemetry() {
        return openTelemetry;
    }

    public Tracer tracer() {
        return tracer;
    }

    /**
     * Lag between an event's write time and {@code nowMs}.
     *
     * @return milliseconds (never negative, to absorb clock skew), or {@code -1} when the write
     *         time is unknown ({@code writtenAtMs <= 0})
     */
    public static long lagMillis(long writtenAtMs, long nowMs) {
        if (writtenAtMs <= 0) {
            return -1;
        }
        return Math.max(0, nowMs - writtenAtMs);
    }

    /** Records indexing lag; negative (unknown) values are ignored. */
    public void recordLag(long lagMs) {
        if (lagMs >= 0) {
            lag.record(lagMs);
        }
    }

    public void documentsIndexed(int count) {
        if (count > 0) {
            indexed.increment(count);
        }
    }

    public void indexingFailure() {
        failures.increment();
    }

    public void activityDelivered() {
        registry.counter(ACTIVITY_DELIVERED).increment();
    }

    public void activityFailed() {
        registry.counter(ACTIVITY_FAILED).increment();
    }

    public void activityDeadLettered() {
        registry.counter(ACTIVITY_DEAD_LETTERED).increment();
    }

    public void activityDlqPublishFailed() {
        registry.counter(ACTIVITY_DLQ_PUBLISH_FAILURES).increment();
    }

    /** Counts one inline fan-out (publish fallback) with {@code outcome} {@code success} or {@code error}. */
    public void activityInline(boolean success) {
        registry.counter(ACTIVITY_INLINE, "outcome", success ? "success" : "error").increment();
    }

    /** Registers the backlog gauge; the caller must keep {@code pending} strongly reachable. */
    public void registerActivityPending(java.util.concurrent.atomic.AtomicLong pending) {
        io.micrometer.core.instrument.Gauge.builder(ACTIVITY_PENDING, pending, java.util.concurrent.atomic.AtomicLong::get)
                .description("Activity fan-out events not yet acknowledged")
                .register(registry);
    }

    /** Starts a timed, traced operation made current on this thread. Close it when done. */
    public Op timedOp(String spanName, String timerName, SpanKind kind, String... extraTags) {
        return new Op(spanName, timerName, kind, true, extraTags);
    }

    /** Like {@link #timedOp} but the span is not made current (for asynchronous completion). */
    public Op detachedOp(String spanName, String timerName, SpanKind kind, String... extraTags) {
        return new Op(spanName, timerName, kind, false, extraTags);
    }

    public SpanBuilder spanBuilder(String name) {
        return tracer.spanBuilder(name);
    }

    /** One timed and traced operation. Call {@link #fail} on error, then {@link #close}. */
    public final class Op implements AutoCloseable {
        private final Span span;
        private final Scope scope;
        private final String timerName;
        private final String[] extraTags;
        private final long startNanos = System.nanoTime();
        private volatile boolean failed;
        private boolean closed;

        private Op(String spanName, String timerName, SpanKind kind, boolean makeCurrent, String... extraTags) {
            if (extraTags.length % 2 != 0) {
                throw new IllegalArgumentException("extraTags must be key/value pairs");
            }
            this.timerName = timerName;
            this.extraTags = extraTags;
            this.span = tracer.spanBuilder(spanName).setSpanKind(kind).startSpan();
            this.scope = makeCurrent ? span.makeCurrent() : null;
        }

        public Span span() {
            return span;
        }

        public void fail(Throwable t) {
            failed = true;
            span.recordException(t);
            span.setStatus(StatusCode.ERROR);
        }

        @Override
        public void close() {
            if (closed) {
                return;
            }
            closed = true;
            if (scope != null) {
                scope.close();
            }
            span.end();
            if (timerName != null) {
                Timer.Builder builder = Timer.builder(timerName)
                        .tag("outcome", failed ? "error" : "success");
                if (extraTags.length > 0) {
                    builder.tags(extraTags);
                }
                builder.publishPercentileHistogram()
                        .minimumExpectedValue(Duration.ofMillis(1))
                        .maximumExpectedValue(Duration.ofSeconds(30))
                        .register(registry)
                        .record(System.nanoTime() - startNanos, TimeUnit.NANOSECONDS);
            }
        }
    }
}
