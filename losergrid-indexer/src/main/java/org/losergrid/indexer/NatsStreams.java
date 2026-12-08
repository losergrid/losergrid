package org.losergrid.indexer;

import io.nats.client.JetStreamApiException;
import io.nats.client.JetStreamManagement;
import io.nats.client.api.StorageType;
import io.nats.client.api.StreamConfiguration;
import java.io.IOException;
import org.losergrid.core.event.EntityEvent;

/**
 * NATS JetStream stream and subject conventions for LoserGrid indexing events.
 */
public final class NatsStreams {

    public static final String EVENTS_STREAM = "LOSERGRID_EVENTS";
    public static final String EVENTS_SUBJECT_PREFIX = "losergrid.";
    public static final String EVENTS_WILDCARD = "losergrid.>";

    public static final String DLQ_STREAM = "LOSERGRID_DLQ";
    public static final String DLQ_PREFIX = "dlq.";
    public static final String DLQ_WILDCARD = "dlq.losergrid.>";

    public static final String INDEXER_DURABLE = "losergrid-solr-indexer";

    /**
     * Activity fan-out has its own stream and durable consumer. Its subject must not match
     * {@link #EVENTS_WILDCARD}, or the Solr indexer would receive (and reject) its messages.
     */
    public static final String ACTIVITY_STREAM = "LOSERGRID_ACTIVITIES";
    public static final String ACTIVITY_FANOUT_SUBJECT = "activities.fanout";
    public static final String ACTIVITY_WILDCARD = "activities.>";
    public static final String ACTIVITY_DLQ_SUBJECT = DLQ_PREFIX + "losergrid.activities.fanout";
    public static final String ACTIVITY_DURABLE = "losergrid-activity-fanout";

    private NatsStreams() {
    }

    public static String subjectFor(EntityEvent.Type type) {
        return EVENTS_SUBJECT_PREFIX + type.subject();
    }

    public static void ensureStreams(JetStreamManagement jsm) throws IOException, JetStreamApiException {
        ensureStream(jsm, EVENTS_STREAM, EVENTS_WILDCARD);
        ensureStream(jsm, DLQ_STREAM, DLQ_WILDCARD);
        ensureStream(jsm, ACTIVITY_STREAM, ACTIVITY_WILDCARD);
    }

    private static void ensureStream(JetStreamManagement jsm, String name, String subject)
            throws IOException, JetStreamApiException {
        try {
            jsm.getStreamInfo(name);
            return;
        } catch (JetStreamApiException e) {
            if (e.getErrorCode() != 404) {
                throw e;
            }
        }

        StreamConfiguration config = StreamConfiguration.builder()
                .name(name)
                .subjects(subject)
                .storageType(StorageType.File)
                .build();
        try {
            jsm.addStream(config);
        } catch (JetStreamApiException e) {
            // Ignore race if another node created the stream concurrently.
            jsm.getStreamInfo(name);
        }
    }
}
