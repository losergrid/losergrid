package org.losergrid.indexer;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.nats.client.Connection;
import io.nats.client.JetStream;
import io.nats.client.JetStreamApiException;
import io.nats.client.JetStreamSubscription;
import io.nats.client.Message;
import io.nats.client.PullSubscribeOptions;
import io.nats.client.api.ConsumerConfiguration;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.time.Duration;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import org.losergrid.core.event.ActivityEvent;
import org.losergrid.storage.cql.ActivityFanout;

/**
 * Virtual-thread pull consumer on the activity stream. For each {@link ActivityEvent} it writes
 * feed rows for the audience through {@link ActivityFanout}, in bounded chunks. Fan-out writes are
 * idempotent, so redelivery is safe; messages that keep failing go to the DLQ stream.
 */
public final class ActivityFanoutWorker implements AutoCloseable {

    public static final int DEFAULT_BATCH_SIZE = 10;
    public static final int DEFAULT_MAX_DELIVER = 5;

    private final JetStream jetStream;
    private final JetStreamSubscription subscription;
    private final ActivityFanout fanout;
    private final ObjectMapper mapper;
    private final int batchSize;
    private final int maxDeliver;

    private final AtomicBoolean running = new AtomicBoolean(false);
    private final AtomicLong processedCount = new AtomicLong();
    private final AtomicLong dlqCount = new AtomicLong();
    private final AtomicLong errorCount = new AtomicLong();
    private Thread workerThread;

    public ActivityFanoutWorker(Connection nats, ActivityFanout fanout, ObjectMapper mapper) {
        this(nats, fanout, mapper, DEFAULT_BATCH_SIZE, DEFAULT_MAX_DELIVER);
    }

    public ActivityFanoutWorker(Connection nats, ActivityFanout fanout, ObjectMapper mapper,
                                int batchSize, int maxDeliver) {
        Objects.requireNonNull(nats, "nats");
        this.fanout = Objects.requireNonNull(fanout, "fanout");
        this.mapper = Objects.requireNonNull(mapper, "mapper");
        if (batchSize < 1 || maxDeliver < 1) {
            throw new IllegalArgumentException("batchSize and maxDeliver must be >= 1");
        }
        this.batchSize = batchSize;
        this.maxDeliver = maxDeliver;
        try {
            NatsStreams.ensureStreams(nats.jetStreamManagement());
            this.jetStream = nats.jetStream();
            ConsumerConfiguration cc = ConsumerConfiguration.builder()
                    .durable(NatsStreams.ACTIVITY_DURABLE)
                    .maxDeliver(maxDeliver)
                    .ackWait(Duration.ofSeconds(60))
                    .build();
            PullSubscribeOptions options = PullSubscribeOptions.builder()
                    .stream(NatsStreams.ACTIVITY_STREAM)
                    .configuration(cc)
                    .build();
            this.subscription = jetStream.subscribe(NatsStreams.ACTIVITY_WILDCARD, options);
        } catch (IOException e) {
            throw new UncheckedIOException("Failed to initialize activity fan-out consumer", e);
        } catch (JetStreamApiException e) {
            throw new IllegalStateException("Failed to initialize activity fan-out consumer", e);
        }
    }

    public synchronized void start() {
        if (running.compareAndSet(false, true)) {
            workerThread = Thread.ofVirtual().name("lg-activity-fanout").start(this::runLoop);
        }
    }

    @Override
    public void close() {
        running.set(false);
        Thread t = workerThread;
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
            } catch (RuntimeException e) {
                if (!running.get()) {
                    break;
                }
                errorCount.incrementAndGet();
                continue;
            }
            if (messages == null) {
                continue;
            }
            for (Message msg : messages) {
                handle(msg);
            }
        }
    }

    private void handle(Message msg) {
        ActivityEvent event;
        try {
            event = mapper.readValue(msg.getData(), ActivityEvent.class);
        } catch (IOException | RuntimeException e) {
            sendToDlqAndTerm(msg);
            return;
        }
        try {
            fanout.fanOut(event.appId(), event.activityId(), event.sourceCollection(), event.sourceId());
            msg.ack();
            processedCount.incrementAndGet();
        } catch (RuntimeException e) {
            errorCount.incrementAndGet();
            long delivered = msg.metaData() != null ? msg.metaData().deliveredCount() : 1L;
            if (delivered >= maxDeliver) {
                sendToDlqAndTerm(msg);
            } else {
                msg.nak();
            }
        }
    }

    private void sendToDlqAndTerm(Message msg) {
        try {
            jetStream.publish(NatsStreams.ACTIVITY_DLQ_SUBJECT, msg.getData());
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
