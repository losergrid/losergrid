package org.losergrid.core.exception;

/** Maps to HTTP 404 Not Found. */
public class NotFoundException extends LoserGridException {

    public NotFoundException(String errorCode, String message) {
        super(404, errorCode, message);
    }
}
