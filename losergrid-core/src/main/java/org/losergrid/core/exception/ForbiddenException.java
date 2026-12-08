package org.losergrid.core.exception;

/** Maps to HTTP 403 Forbidden: the caller is authenticated but lacks permission. */
public class ForbiddenException extends LoserGridException {

    public ForbiddenException(String errorCode, String message) {
        super(403, errorCode, message);
    }
}
