package org.losergrid.core.exception;

import java.util.Objects;

/** Base runtime exception mapped to a Usergrid-style JSON error response. */
public abstract class LoserGridException extends RuntimeException {

    private final int statusCode;
    private final String errorCode;

    protected LoserGridException(int statusCode, String errorCode, String message) {
        super(Objects.requireNonNull(message, "message"));
        this.statusCode = statusCode;
        this.errorCode = Objects.requireNonNull(errorCode, "errorCode");
    }

    protected LoserGridException(int statusCode, String errorCode, String message, Throwable cause) {
        super(Objects.requireNonNull(message, "message"), cause);
        this.statusCode = statusCode;
        this.errorCode = Objects.requireNonNull(errorCode, "errorCode");
    }

    public int statusCode() {
        return statusCode;
    }

    public String errorCode() {
        return errorCode;
    }
}
