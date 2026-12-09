package org.losergrid.api.activity;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.losergrid.core.event.ActivityEvent;
import org.losergrid.core.exception.BadRequestException;
import org.losergrid.core.exception.ServiceUnavailableException;
import org.losergrid.indexer.Telemetry;
import org.losergrid.core.model.Entity;

class ActivityServiceTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private final Telemetry telemetry = Telemetry.noop();
    private final ActivityService service = new ActivityService(null, null, MAPPER, telemetry, Duration.ZERO);

    private static Entity entity(String collection, ObjectNode props) {
        return new Entity(UUID.randomUUID(), collection, "x", null, 1, Instant.now(), Instant.now(), props);
    }

    @Test
    void defaultsActorFromUserAndPublishedToNow() {
        Entity user = entity("users", MAPPER.createObjectNode()
                .put("username", "dave").put("name", "Dave J").put("email", "d@x.dev")
                .put("picture", "http://img/d.png"));
        ObjectNode activity = service.prepare(user, MAPPER.createObjectNode().put("verb", "post"));

        assertThat(activity.at("/actor/displayName").asText()).isEqualTo("Dave J");
        assertThat(activity.at("/actor/username").asText()).isEqualTo("dave");
        assertThat(activity.at("/actor/uuid").asText()).isEqualTo(user.uuid().toString());
        assertThat(activity.at("/actor/objectType").asText()).isEqualTo("person");
        assertThat(activity.at("/actor/image/url").asText()).isEqualTo("http://img/d.png");
        assertThat(activity.get("published").asLong()).isPositive();
    }

    @Test
    void keepsSuppliedActorAndPublished() {
        Entity user = entity("users", MAPPER.createObjectNode().put("username", "dave"));
        ObjectNode body = MAPPER.createObjectNode().put("verb", "post").put("published", 42);
        body.putObject("actor").put("displayName", "Someone");
        ObjectNode activity = service.prepare(user, body);

        assertThat(activity.at("/actor/displayName").asText()).isEqualTo("Someone");
        assertThat(activity.get("published").asLong()).isEqualTo(42);
    }

    @Test
    void groupActorUsesTitleOrPath() {
        Entity group = entity("groups", MAPPER.createObjectNode().put("path", "devs").put("title", "Devs"));
        assertThat(service.defaultActor(group).get("displayName").asText()).isEqualTo("Devs");
        Entity untitled = entity("groups", MAPPER.createObjectNode().put("path", "ops"));
        assertThat(service.defaultActor(untitled).get("displayName").asText()).isEqualTo("ops");
    }

    @Test
    void rejectsMissingVerbAndNonObjectBody() {
        Entity user = entity("users", MAPPER.createObjectNode().put("username", "dave"));
        assertThatThrownBy(() -> service.prepare(user, MAPPER.createObjectNode().put("content", "x")))
                .isInstanceOf(BadRequestException.class);
        assertThatThrownBy(() -> service.prepare(user, MAPPER.createArrayNode()))
                .isInstanceOf(BadRequestException.class);
    }

    @Test
    void onlyUsersAndGroupsOwnActivities() {
        assertThat(ActivityService.isSource("users")).isTrue();
        assertThat(ActivityService.isSource("groups")).isTrue();
        assertThat(ActivityService.isSource("posts")).isFalse();
    }

    private static ActivityEvent event() {
        return new ActivityEvent(UUID.randomUUID(), UUID.randomUUID(), "users", UUID.randomUUID());
    }

    private double inline(String outcome) {
        return telemetry.registry().counter(Telemetry.ACTIVITY_INLINE, "outcome", outcome).count();
    }

    @Test
    void retriesPublishBeforeFallingBack() {
        AtomicInteger publishes = new AtomicInteger();
        AtomicInteger inlineRuns = new AtomicInteger();
        service.deliver(event(), true, e -> publishes.incrementAndGet() == 3, inlineRuns::incrementAndGet);
        assertThat(publishes).hasValue(3);
        assertThat(inlineRuns).hasValue(0);
    }

    @Test
    void failedPublishFallsBackToInlineAndRetriesIt() {
        AtomicInteger inlineRuns = new AtomicInteger();
        service.deliver(event(), true, e -> false, () -> {
            if (inlineRuns.incrementAndGet() < 3) {
                throw new IllegalStateException("cassandra hiccup");
            }
        });
        assertThat(inlineRuns).hasValue(3);
        assertThat(inline("success")).isEqualTo(1.0);
        assertThat(inline("error")).isZero();
    }

    @Test
    void natsDisabledFansOutInlineWithoutPublishing() {
        AtomicInteger publishes = new AtomicInteger();
        AtomicInteger inlineRuns = new AtomicInteger();
        service.deliver(event(), false, e -> {
            publishes.incrementAndGet();
            return false;
        }, inlineRuns::incrementAndGet);
        assertThat(publishes).hasValue(0);
        assertThat(inlineRuns).hasValue(1);
    }

    @Test
    void lostFanOutIsReportedNotSwallowed() {
        assertThatThrownBy(() -> service.deliver(event(), true, e -> false, () -> {
            throw new IllegalStateException("down");
        })).isInstanceOf(ServiceUnavailableException.class);
        assertThat(inline("error")).isEqualTo(1.0);
    }
}
