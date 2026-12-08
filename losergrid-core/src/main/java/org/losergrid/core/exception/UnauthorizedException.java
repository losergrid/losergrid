package org.losergrid.core.exception;

/** Maps to HTTP 401 Unauthorized: the caller is not authenticated, or the token is invalid. */
public class UnauthorizedException extends LoserGridException {

    public UnauthorizedException(String errorCode, String message) {
        super(401, errorCode, message);
    }
}
