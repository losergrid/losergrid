package org.losergrid.indexer;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.nats.client.JetStream;
import io.nats.client.JetStreamApiException;
import io.nats.client.impl.Headers;
import io.opentelemetry.api.trace.SpanKind;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.Objects;
import org.losergrid.core.event.ActivityEvent;
import org.losergrid.core.event.EntityEvent;

/**
 * Publishes {@link EntityEvent}s to NATS JetStream after CQL mutations.
 */
public final class NatsEventPublisher {

    private final JetStream jetStream;
    private final ObjectMapper mapper;
    private final Telemetry telemetry;

    public NatsEventPublisher(JetStream jetStream, ObjectMapper mapper) {
        this(jetStream, mapper, Telemetry.noop());
    }

    public NatsEventPublisher(JetStream jetStream, ObjectMapper mapper, Telemetry telemetry) {
        this.jetStream = Objects.requireNonNull(jetStream, "jetStream");
        this.mapper = Objects.requireNonNull(mapper, "mapper");
        this.telemetry = Objects.requireNonNull(telemetry, "telemetry");
    }

    public void publish(EntityEvent event) {
        Objects.requireNonNull(event, "event");
        try (Telemetry.Op op = telemetry.timedOp("nats.publish", Telemetry.NATS_PUBLISH, SpanKind.PRODUCER)) {
            try {
                op.span().setAttribute("messaging.system", "nats");
                byte[] payload = mapper.writeValueAsBytes(event);
                // Headers are built inside the span so the indexer links to it.
                Headers headers = TraceHeaders.outgoing(telemetry.openTelemetry(), System.currentTimeMillis());
                jetStream.publish(NatsStreams.subjectFor(event.type()), headers, payload);
            } catch (IOException e) {
                op.fail(e);
                throw new UncheckedIOException("Failed to publish indexing event " + event, e);
            } catch (JetStreamApiException e) {
                op.fail(e);
                throw new IllegalStateException("JetStream rejected event " + event, e);
            } catch (RuntimeException e) {
                op.fail(e);
                throw e;
            }
        }
    }

    /** Publishes an activity fan-out request to the activity stream. */
    public void publish(ActivityEvent event) {
        Objects.requireNonNull(event, "event");
        try {
            jetStream.publish(NatsStreams.ACTIVITY_FANOUT_SUBJECT, mapper.writeValueAsBytes(event));
        } catch (IOException e) {
            throw new UncheckedIOException("Failed to publish activity event " + event, e);
        } catch (JetStreamApiException e) {
            throw new IllegalStateException("JetStream rejected activity event " + event, e);
        }
    }
}
