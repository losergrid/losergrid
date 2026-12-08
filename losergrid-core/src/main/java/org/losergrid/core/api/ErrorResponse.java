package org.losergrid.core.api;

import com.fasterxml.jackson.annotation.JsonProperty;

/**
 * Usergrid-compatible JSON error envelope.
 */
public record ErrorResponse(
        String error,
        long timestamp,
        long duration,
        @JsonProperty("error_description") String errorDescription) {

    public static ErrorResponse of(String error, String description) {
        return new ErrorResponse(error, System.currentTimeMillis(), 0L, description);
    }
}
