package org.losergrid.core.exception;

/** Maps to HTTP 409 Conflict. */
public class ConflictException extends LoserGridException {

    public ConflictException(String errorCode, String message) {
        super(409, errorCode, message);
    }
}
