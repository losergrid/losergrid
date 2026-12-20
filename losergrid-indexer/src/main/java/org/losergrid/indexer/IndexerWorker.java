package org.losergrid.indexer;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.nats.client.Connection;
import io.nats.client.JetStream;
import io.nats.client.JetStreamApiException;
import io.nats.client.JetStreamSubscription;
import io.nats.client.Message;
import io.nats.client.PullSubscribeOptions;
import io.nats.client.api.ConsumerConfiguration;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.SpanBuilder;
import io.opentelemetry.api.trace.SpanContext;
import io.opentelemetry.api.trace.SpanKind;
import io.opentelemetry.api.trace.StatusCode;
import io.opentelemetry.context.Scope;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import org.losergrid.core.event.EntityEvent;
import org.losergrid.search.IndexBatchResult;

/**
 * Virtual-thread NATS JetStream pull-consumer worker that batches entity/edge events
 * into {@link EntityIndexingService} and routes poison or exhausted messages to the DLQ stream.
 */
public final class IndexerWorker implements AutoCloseable {

    public static final int DEFAULT_BATCH_SIZE = 100;
    public static final int DEFAULT_MAX_DELIVER = 3;
    private static final int MAX_SPAN_LINKS = 50;

    private final Connection nats;
    private final JetStream jetStream;
    private final JetStreamSubscription subscription;
    private final EntityIndexingService indexer;
    private final ObjectMapper mapper;
    private final int batchSize;
    private final int maxDeliver;
    private final Telemetry telemetry;

    private final AtomicBoolean running = new AtomicBoolean(false);
    private final AtomicLong processedCount = new AtomicLong();
    private final AtomicLong dlqCount = new AtomicLong();
    private final AtomicLong errorCount = new AtomicLong();
    private Thread workerThread;

    public IndexerWorker(Connection nats, EntityIndexingService indexer, ObjectMapper mapper) {
        this(nats, indexer, mapper, DEFAULT_BATCH_SIZE, DEFAULT_MAX_DELIVER);
    }

    public IndexerWorker(Connection nats, EntityIndexingService indexer, ObjectMapper mapper, Telemetry telemetry) {
        this(nats, indexer, mapper, DEFAULT_BATCH_SIZE, DEFAULT_MAX_DELIVER, telemetry);
    }

    public IndexerWorker(
            Connection nats,
            EntityIndexingService indexer,
            ObjectMapper mapper,
            int batchSize,
            int maxDeliver) {
        this(nats, indexer, mapper, batchSize, maxDeliver, Telemetry.noop());
    }

    public IndexerWorker(
            Connection nats,
            EntityIndexingService indexer,
            ObjectMapper mapper,
            int batchSize,
            int maxDeliver,
            Telemetry telemetry) {
        this.telemetry = Objects.requireNonNull(telemetry, "telemetry");
        this.nats = Objects.requireNonNull(nats, "nats");
        this.indexer = Objects.requireNonNull(indexer, "indexer");
        this.mapper = Objects.requireNonNull(mapper, "mapper");
        if (batchSize < 1) {
            throw new IllegalArgumentException("batchSize must be >= 1");
        }
        if (maxDeliver < 1) {
            throw new IllegalArgumentException("maxDeliver must be >= 1");
        }
        this.batchSize = batchSize;
        this.maxDeliver = maxDeliver;

        try {
            NatsStreams.ensureStreams(nats.jetStreamManagement());
            this.jetStream = nats.jetStream();
            ConsumerConfiguration cc = ConsumerConfiguration.builder()
                    .durable(NatsStreams.INDEXER_DURABLE)
                    .maxDeliver(maxDeliver)
                    .ackWait(Duration.ofSeconds(30))
                    .build();
            PullSubscribeOptions pullOptions = PullSubscribeOptions.builder()
                    .stream(NatsStreams.EVENTS_STREAM)
                    .configuration(cc)
                    .build();
            this.subscription = jetStream.subscribe(NatsStreams.EVENTS_WILDCARD, pullOptions);
        } catch (IOException e) {
            throw new UncheckedIOException("Failed to initialize JetStream indexer consumer", e);
        } catch (JetStreamApiException e) {
            throw new IllegalStateException("Failed to initialize JetStream indexer consumer", e);
        }
    }

    public synchronized void start() {
        if (running.compareAndSet(false, true)) {
            this.workerThread = Thread.ofVirtual()
                    .name("lg-indexer-worker")
                    .start(this::runLoop);
        }
    }

    @Override
    public void close() {
        running.set(false);
        Thread t = this.workerThread;
        if (t != null) {
            t.interrupt();
            try {
                t.join(5000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        try {
            subscription.unsubscribe();
        } catch (RuntimeException ignored) {
            // Connection may already be closing.
        }
    }

    public long processedCount() {
        return processedCount.get();
    }

    public long dlqCount() {
        return dlqCount.get();
    }

    public long errorCount() {
        return errorCount.get();
    }

    private void runLoop() {
        while (running.get() && !Thread.currentThread().isInterrupted()) {
            List<Message> messages;
            try {
                messages = subscription.fetch(batchSize, Duration.ofMillis(200));
            } catch (IllegalStateException e) {
                if (!running.get()) {
                    break;
                }
                errorCount.incrementAndGet();
                continue;
            } catch (RuntimeException e) {
                errorCount.incrementAndGet();
                continue;
            }

            if (messages == null || messages.isEmpty()) {
                continue;
            }

            List<Message> validMessages = new ArrayList<>(messages.size());
            List<EntityEvent> validEvents = new ArrayList<>(messages.size());

            for (Message msg : messages) {
                try {
                    EntityEvent event = mapper.readValue(msg.getData(), EntityEvent.class);
                    validMessages.add(msg);
                    validEvents.add(event);
                } catch (JsonProcessingException e) {
                    sendToDlqAndTerm(msg);
                } catch (IOException e) {
                    sendToDlqAndTerm(msg);
                }
            }

            if (validEvents.isEmpty()) {
                continue;
            }

            // One span per batch, linked (not parented) to each producing request's span.
            SpanBuilder spanBuilder = telemetry.spanBuilder("indexer.index_batch")
                    .setSpanKind(SpanKind.CONSUMER)
                    .setNoParent()
                    .setAttribute("messaging.system", "nats")
                    .setAttribute("messaging.batch.message_count", (long) validMessages.size());
            int linked = 0;
            for (Message msg : validMessages) {
                if (linked++ >= MAX_SPAN_LINKS) {
                    break;
                }
                SpanContext remote = Span.fromContext(TraceHeaders.extract(telemetry.openTelemetry(),
                        msg.getHeaders())).getSpanContext();
                if (remote.isValid()) {
                    spanBuilder.addLink(remote);
                }
            }
            Span span = spanBuilder.startSpan();
            try (Scope ignored = span.makeCurrent()) {
                IndexBatchResult result = indexer.indexEvents(validEvents, false);
                for (Message msg : validMessages) {
                    msg.ack();
                }
                processedCount.addAndGet(validEvents.size());
                telemetry.documentsIndexed(result.upserted() + result.deleted());
                recordLag(validMessages);
            } catch (RuntimeException e) {
                span.recordException(e);
                span.setStatus(StatusCode.ERROR);
                errorCount.incrementAndGet();
                telemetry.indexingFailure();
                for (Message msg : validMessages) {
                    long delivered = msg.metaData() != null ? msg.metaData().deliveredCount() : 1L;
                    if (delivered >= maxDeliver) {
                        sendToDlqAndTerm(msg);
                    } else {
                        msg.nak();
                    }
                }
            } finally {
                span.end();
            }
        }
    }

    private void recordLag(List<Message> messages) {
        long now = System.currentTimeMillis();
        for (Message msg : messages) {
            long writtenAt = TraceHeaders.timestamp(msg.getHeaders());
            if (writtenAt <= 0) {
                // Events from older API versions carry no header; fall back to the server's receive time.
                try {
                    writtenAt = msg.metaData().timestamp().toInstant().toEpochMilli();
                } catch (RuntimeException e) {
                    writtenAt = 0;
                }
            }
            telemetry.recordLag(Telemetry.lagMillis(writtenAt, now));
        }
    }

    private void sendToDlqAndTerm(Message msg) {
        telemetry.indexingFailure();
        try {
            jetStream.publish(NatsStreams.DLQ_PREFIX + msg.getSubject(), msg.getData());
            dlqCount.incrementAndGet();
        } catch (IOException | JetStreamApiException ignored) {
            errorCount.incrementAndGet();
        } finally {
            try {
                msg.term();
            } catch (RuntimeException ignored) {
                // Ignore if already closed.
            }
        }
    }
}
