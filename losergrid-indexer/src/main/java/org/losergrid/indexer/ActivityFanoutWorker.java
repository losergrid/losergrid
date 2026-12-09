package org.losergrid.indexer;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.nats.client.Connection;
import io.nats.client.JetStream;
import io.nats.client.JetStreamApiException;
import io.nats.client.JetStreamSubscription;
import io.nats.client.Message;
import io.nats.client.PullSubscribeOptions;
import io.nats.client.api.ConsumerConfiguration;
import io.nats.client.api.ConsumerInfo;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.time.Duration;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import org.losergrid.core.event.ActivityEvent;
import org.losergrid.storage.cql.ActivityFanout;

/**
 * Virtual-thread pull consumer on the activity stream. For each {@link ActivityEvent} it writes
 * feed rows for the audience through {@link ActivityFanout}, in bounded chunks. Fan-out writes are
 * idempotent, so redelivery is safe; messages that keep failing go to the DLQ stream.
 *
 * <p>A message is terminated only after the DLQ publish is acknowledged. If the DLQ publish fails
 * (after a few quick retries) the message is nak'ed with a delay so JetStream redelivers it, and
 * the failure is counted and logged. JetStream stops redelivering once {@code maxDeliver} is
 * reached, so if the DLQ stays down that long the event remains in the activity stream (the log
 * line names its sequence) and can be replayed by hand; it is never silently terminated.
 */
public final class ActivityFanoutWorker implements AutoCloseable {

    public static final int DEFAULT_BATCH_SIZE = 10;
    public static final int DEFAULT_MAX_DELIVER = 5;
    static final Duration DLQ_NAK_DELAY = Duration.ofSeconds(5);
    static final int DLQ_PUBLISH_ATTEMPTS = 3;
    private static final long PENDING_REFRESH_MS = 5_000;

    private static final System.Logger LOG = System.getLogger(ActivityFanoutWorker.class.getName());

    /** The fan-out write; {@link ActivityFanout#fanOut} in production. */
    @FunctionalInterface
    interface FanoutAction {
        void fanOut(UUID appId, UUID activityId, String sourceCollection, UUID sourceId);
    }

    private final JetStream jetStream;
    private final JetStreamSubscription subscription;
    private final FanoutAction fanout;
    private final ObjectMapper mapper;
    private final int batchSize;
    private final int maxDeliver;
    private final Telemetry telemetry;
    private final Duration dlqRetryPause;

    private final AtomicBoolean running = new AtomicBoolean(false);
    private final AtomicLong processedCount = new AtomicLong();
    private final AtomicLong dlqCount = new AtomicLong();
    private final AtomicLong errorCount = new AtomicLong();
    private final AtomicLong dlqPublishFailureCount = new AtomicLong();
    private final AtomicLong pending = new AtomicLong();
    private long lastPendingRefresh;
    private Thread workerThread;

    public ActivityFanoutWorker(Connection nats, ActivityFanout fanout, ObjectMapper mapper) {
        this(nats, fanout, mapper, DEFAULT_BATCH_SIZE, DEFAULT_MAX_DELIVER, Telemetry.noop());
    }

    public ActivityFanoutWorker(Connection nats, ActivityFanout fanout, ObjectMapper mapper, Telemetry telemetry) {
        this(nats, fanout, mapper, DEFAULT_BATCH_SIZE, DEFAULT_MAX_DELIVER, telemetry);
    }

    public ActivityFanoutWorker(Connection nats, ActivityFanout fanout, ObjectMapper mapper,
                                int batchSize, int maxDeliver) {
        this(nats, fanout, mapper, batchSize, maxDeliver, Telemetry.noop());
    }

    public ActivityFanoutWorker(Connection nats, ActivityFanout fanout, ObjectMapper mapper,
                                int batchSize, int maxDeliver, Telemetry telemetry) {
        Objects.requireNonNull(nats, "nats");
        Objects.requireNonNull(fanout, "fanout");
        this.fanout = fanout::fanOut;
        this.mapper = Objects.requireNonNull(mapper, "mapper");
        this.telemetry = Objects.requireNonNull(telemetry, "telemetry");
        if (batchSize < 1 || maxDeliver < 1) {
            throw new IllegalArgumentException("batchSize and maxDeliver must be >= 1");
        }
        this.batchSize = batchSize;
        this.maxDeliver = maxDeliver;
        this.dlqRetryPause = Duration.ofMillis(200);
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
        telemetry.registerActivityPending(pending);
    }

    /** For tests: runs the worker against a fake JetStream and subscription. */
    ActivityFanoutWorker(JetStream jetStream, JetStreamSubscription subscription, FanoutAction fanout,
                         ObjectMapper mapper, int maxDeliver, Telemetry telemetry, Duration dlqRetryPause) {
        this.jetStream = jetStream;
        this.subscription = subscription;
        this.fanout = fanout;
        this.mapper = mapper;
        this.batchSize = DEFAULT_BATCH_SIZE;
        this.maxDeliver = maxDeliver;
        this.telemetry = telemetry;
        this.dlqRetryPause = dlqRetryPause;
        telemetry.registerActivityPending(pending);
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

    public long dlqPublishFailureCount() {
        return dlqPublishFailureCount.get();
    }

    /** Events published but not yet acknowledged, as of the last refresh (every few seconds). */
    public long pendingCount() {
        return pending.get();
    }

    private void runLoop() {
        while (running.get() && !Thread.currentThread().isInterrupted()) {
            refreshPending();
            runOnce();
        }
    }

    /** One fetch-and-handle cycle. */
    void runOnce() {
        List<Message> messages;
        try {
            messages = subscription.fetch(batchSize, Duration.ofMillis(200));
        } catch (RuntimeException e) {
            if (running.get()) {
                errorCount.incrementAndGet();
            }
            return;
        }
        if (messages == null) {
            return;
        }
        for (Message msg : messages) {
            handle(msg);
        }
    }

    private void refreshPending() {
        long now = System.currentTimeMillis();
        if (now - lastPendingRefresh < PENDING_REFRESH_MS) {
            return;
        }
        lastPendingRefresh = now;
        try {
            ConsumerInfo info = subscription.getConsumerInfo();
            pending.set(info.getNumPending() + info.getNumAckPending());
        } catch (IOException | JetStreamApiException | RuntimeException e) {
            // Keep the last value; the metric is a hint, not a control path.
        }
    }

    private void handle(Message msg) {
        ActivityEvent event;
        try {
            event = mapper.readValue(msg.getData(), ActivityEvent.class);
        } catch (IOException | RuntimeException e) {
            errorCount.incrementAndGet();
            telemetry.activityFailed();
            sendToDlqAndTerm(msg);
            return;
        }
        try {
            fanout.fanOut(event.appId(), event.activityId(), event.sourceCollection(), event.sourceId());
            msg.ack();
            processedCount.incrementAndGet();
            telemetry.activityDelivered();
        } catch (RuntimeException e) {
            errorCount.incrementAndGet();
            telemetry.activityFailed();
            long delivered = msg.metaData() != null ? msg.metaData().deliveredCount() : 1L;
            LOG.log(System.Logger.Level.WARNING, "Activity fan-out failed for activity "
                    + event.activityId() + " (delivery " + delivered + " of " + maxDeliver + ")", e);
            if (delivered >= maxDeliver) {
                sendToDlqAndTerm(msg);
            } else {
                msg.nak();
            }
        }
    }

    /**
     * Publishes the message to the DLQ stream and terminates it only once the publish is
     * acknowledged. On failure the message is nak'ed with a delay so it is redelivered.
     */
    private void sendToDlqAndTerm(Message msg) {
        Exception last = null;
        for (int attempt = 1; attempt <= DLQ_PUBLISH_ATTEMPTS; attempt++) {
            try {
                jetStream.publish(NatsStreams.ACTIVITY_DLQ_SUBJECT, msg.getData());
                dlqCount.incrementAndGet();
                telemetry.activityDeadLettered();
                try {
                    msg.term();
                } catch (RuntimeException ignored) {
                    // Ignore if already closed.
                }
                return;
            } catch (IOException | JetStreamApiException | RuntimeException e) {
                last = e;
                dlqPublishFailureCount.incrementAndGet();
                errorCount.incrementAndGet();
                telemetry.activityDlqPublishFailed();
                if (attempt < DLQ_PUBLISH_ATTEMPTS && !pause()) {
                    break;
                }
            }
        }
        long seq;
        try {
            seq = msg.metaData() != null ? msg.metaData().streamSequence() : -1L;
        } catch (RuntimeException e) {
            seq = -1L;
        }
        LOG.log(System.Logger.Level.ERROR, "Could not publish activity fan-out event (stream sequence "
                + seq + ") to the DLQ; leaving it for redelivery", last);
        try {
            msg.nakWithDelay(DLQ_NAK_DELAY);
        } catch (RuntimeException ignored) {
            // Ack wait will expire and JetStream redelivers.
        }
    }

    private boolean pause() {
        try {
            Thread.sleep(dlqRetryPause);
            return true;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }
}
