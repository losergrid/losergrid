package org.losergrid.indexer;

import io.nats.client.impl.Headers;
import io.opentelemetry.api.OpenTelemetry;
import io.opentelemetry.context.Context;
import io.opentelemetry.context.propagation.TextMapGetter;
import io.opentelemetry.context.propagation.TextMapSetter;
import java.util.List;

/** NATS message headers that carry the write timestamp and the W3C trace context. */
public final class TraceHeaders {

    /** Epoch milliseconds at which the API published (and so committed) the event. */
    public static final String EVENT_TIMESTAMP = "lg-event-ts";

    private static final TextMapSetter<Headers> SETTER = (carrier, key, value) -> {
        if (carrier != null) {
            carrier.put(key, value);
        }
    };

    private static final TextMapGetter<Headers> GETTER = new TextMapGetter<>() {
        @Override
        public Iterable<String> keys(Headers carrier) {
            return carrier == null ? List.of() : carrier.keySet();
        }

        @Override
        public String get(Headers carrier, String key) {
            return carrier == null ? null : carrier.getFirst(key);
        }
    };

    private TraceHeaders() {
    }

    /** Builds headers holding the timestamp and the current trace context (if any). */
    public static Headers outgoing(OpenTelemetry otel, long nowMs) {
        Headers headers = new Headers();
        headers.put(EVENT_TIMESTAMP, Long.toString(nowMs));
        otel.getPropagators().getTextMapPropagator().inject(Context.current(), headers, SETTER);
        return headers;
    }

    /** Extracts the remote trace context from incoming headers (root context when absent). */
    public static Context extract(OpenTelemetry otel, Headers headers) {
        if (headers == null) {
            return Context.root();
        }
        return otel.getPropagators().getTextMapPropagator().extract(Context.root(), headers, GETTER);
    }

    /** Parses the write timestamp header; {@code 0} when absent or malformed. */
    public static long timestamp(Headers headers) {
        if (headers == null) {
            return 0L;
        }
        String raw = headers.getFirst(EVENT_TIMESTAMP);
        if (raw == null) {
            return 0L;
        }
        try {
            return Long.parseLong(raw);
        } catch (NumberFormatException e) {
            return 0L;
        }
    }
}
