package org.losergrid.core.exception;

/** Maps to HTTP 503 Service Unavailable. */
public class ServiceUnavailableException extends LoserGridException {

    public ServiceUnavailableException(String errorCode, String message, Throwable cause) {
        super(503, errorCode, message, cause);
    }
}
