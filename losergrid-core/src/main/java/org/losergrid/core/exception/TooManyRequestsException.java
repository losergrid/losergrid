package org.losergrid.core.exception;

/** Maps to HTTP 429 Too Many Requests, with a {@code Retry-After} header. */
public class TooManyRequestsException extends LoserGridException {

    private final long retryAfterSeconds;

    public TooManyRequestsException(String message, long retryAfterSeconds) {
        super(429, "too_many_requests", message);
        this.retryAfterSeconds = Math.max(1, retryAfterSeconds);
    }

    /** Whole seconds, at least 1, after which the caller may retry. */
    public long retryAfterSeconds() {
        return retryAfterSeconds;
    }
}
