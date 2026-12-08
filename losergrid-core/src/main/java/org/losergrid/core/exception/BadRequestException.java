package org.losergrid.core.exception;

/** Maps to HTTP 400 Bad Request. */
public class BadRequestException extends LoserGridException {

    public BadRequestException(String errorCode, String message) {
        super(400, errorCode, message);
    }

    public BadRequestException(String errorCode, String message, Throwable cause) {
        super(400, errorCode, message, cause);
    }
}
