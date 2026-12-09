package org.losergrid.indexer;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.nats.client.JetStream;
import io.nats.client.JetStreamSubscription;
import io.nats.client.Message;
import java.io.IOException;
import java.lang.reflect.Proxy;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.losergrid.core.event.ActivityEvent;

/** Ack, nak and DLQ behavior of {@link ActivityFanoutWorker} against in-memory fakes. */
class ActivityFanoutWorkerTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    /** A fake message that records how it was settled; nak puts it back on the queue. */
    private static final class Msg {
        final byte[] data;
        final List<String> settled = new ArrayList<>();
        final Message message;

        Msg(byte[] data, Deque<Msg> queue) {
            this.data = data;
            this.message = (Message) Proxy.newProxyInstance(Message.class.getClassLoader(),
                    new Class<?>[] {Message.class}, (p, m, a) -> {
                        switch (m.getName()) {
                            case "getData":
                                return data;
                            case "ack":
                                settled.add("ack");
                                return null;
                            case "term":
                                settled.add("term");
                                return null;
                            case "nak":
                            case "nakWithDelay":
                                settled.add("nak");
                                queue.add(this);
                                return null;
                            case "hashCode":
                                return System.identityHashCode(p);
                            case "equals":
                                return p == a[0];
                            case "toString":
                                return "fake";
                            default:
                                return null;
                        }
                    });
        }
    }

    private static final class Fixture {
        final Deque<Msg> queue = new ArrayDeque<>();
        final AtomicInteger dlqFailuresLeft = new AtomicInteger();
        final List<byte[]> dlq = new ArrayList<>();
        final Telemetry telemetry = Telemetry.noop();
        ActivityFanoutWorker worker;

        Fixture(ActivityFanoutWorker.FanoutAction action, int maxDeliver) {
            JetStream js = (JetStream) Proxy.newProxyInstance(JetStream.class.getClassLoader(),
                    new Class<?>[] {JetStream.class}, (p, m, a) -> {
                        if (m.getName().equals("publish")) {
                            if (dlqFailuresLeft.getAndDecrement() > 0) {
                                throw new IOException("DLQ down");
                            }
                            dlq.add((byte[]) a[1]);
                        }
                        return null;
                    });
            JetStreamSubscription sub = (JetStreamSubscription) Proxy.newProxyInstance(
                    JetStreamSubscription.class.getClassLoader(), new Class<?>[] {JetStreamSubscription.class},
                    (p, m, a) -> {
                        if (m.getName().equals("fetch")) {
                            List<Message> out = new ArrayList<>();
                            Msg next = queue.poll();
                            if (next != null) {
                                out.add(next.message);
                            }
                            return out;
                        }
                        return null;
                    });
            worker = new ActivityFanoutWorker(js, sub, action, MAPPER, maxDeliver, telemetry, Duration.ZERO);
        }

        Msg enqueue(byte[] data) {
            Msg m = new Msg(data, queue);
            queue.add(m);
            return m;
        }

        double count(String name) {
            return telemetry.registry().counter(name).count();
        }
    }

    private static byte[] event() throws Exception {
        return MAPPER.writeValueAsBytes(new ActivityEvent(UUID.randomUUID(), UUID.randomUUID(), "users",
                UUID.randomUUID()));
    }

    @Test
    void deliveredEventIsAckedAndCounted() throws Exception {
        Fixture f = new Fixture((a, b, c, d) -> { }, 3);
        Msg m = f.enqueue(event());
        f.worker.runOnce();

        assertThat(m.settled).containsExactly("ack");
        assertThat(f.worker.processedCount()).isEqualTo(1);
        assertThat(f.count(Telemetry.ACTIVITY_DELIVERED)).isEqualTo(1.0);
    }

    @Test
    void failedFanOutIsNakedAndCounted() throws Exception {
        Fixture f = new Fixture((a, b, c, d) -> {
            throw new IllegalStateException("cassandra down");
        }, 3);
        Msg m = f.enqueue(event());
        f.worker.runOnce();

        assertThat(m.settled).containsExactly("nak");
        assertThat(f.count(Telemetry.ACTIVITY_FAILED)).isEqualTo(1.0);
        assertThat(f.dlq).isEmpty();
    }

    @Test
    void dlqPublishFailureDoesNotTermAndMessageIsRedelivered() throws Exception {
        // Unreadable payload goes straight to the DLQ path.
        Fixture f = new Fixture((a, b, c, d) -> { }, 3);
        f.dlqFailuresLeft.set(ActivityFanoutWorker.DLQ_PUBLISH_ATTEMPTS); // first delivery: every attempt fails
        Msg m = f.enqueue("not json".getBytes());

        f.worker.runOnce();
        assertThat(m.settled).containsExactly("nak");
        assertThat(f.dlq).isEmpty();
        assertThat(f.worker.dlqPublishFailureCount()).isEqualTo(ActivityFanoutWorker.DLQ_PUBLISH_ATTEMPTS);
        assertThat(f.count(Telemetry.ACTIVITY_DLQ_PUBLISH_FAILURES))
                .isEqualTo((double) ActivityFanoutWorker.DLQ_PUBLISH_ATTEMPTS);
        assertThat(f.count(Telemetry.ACTIVITY_DEAD_LETTERED)).isZero();

        // Redelivery: the DLQ is back, so the message is dead-lettered and only now terminated.
        f.worker.runOnce();
        assertThat(m.settled).containsExactly("nak", "term");
        assertThat(f.dlq).hasSize(1);
        assertThat(f.count(Telemetry.ACTIVITY_DEAD_LETTERED)).isEqualTo(1.0);
        assertThat(f.worker.dlqCount()).isEqualTo(1);
    }

    @Test
    void exhaustedDeliveriesGoToDlqAndTermOnlyAfterAck() throws Exception {
        // maxDeliver 1: the first failed delivery is the last, so the DLQ path runs.
        Fixture f = new Fixture((a, b, c, d) -> {
            throw new IllegalStateException("boom");
        }, 1);
        f.dlqFailuresLeft.set(1); // one transient DLQ failure, retried in place
        Msg m = f.enqueue(event());
        f.worker.runOnce();

        assertThat(f.dlq).hasSize(1);
        assertThat(m.settled).containsExactly("term");
        assertThat(f.worker.dlqPublishFailureCount()).isEqualTo(1);
        assertThat(f.count(Telemetry.ACTIVITY_DEAD_LETTERED)).isEqualTo(1.0);
    }

    @Test
    void pendingGaugeIsRegistered() {
        Fixture f = new Fixture((a, b, c, d) -> { }, 3);
        assertThat(f.telemetry.registry().get(Telemetry.ACTIVITY_PENDING).gauge().value()).isZero();
    }
}
