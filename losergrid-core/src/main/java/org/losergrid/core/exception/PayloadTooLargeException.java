package org.losergrid.core.exception;

/** Maps to HTTP 413 Content Too Large. */
public class PayloadTooLargeException extends LoserGridException {

    public PayloadTooLargeException(String errorCode, String message) {
        super(413, errorCode, message);
    }
}
