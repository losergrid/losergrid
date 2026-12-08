package org.losergrid.core.api;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.List;
import java.util.Map;

/**
 * Canonical Usergrid REST response envelope for collection and entity operations.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record UsergridResponse(
        String action,
        String application,
        Map<String, List<String>> params,
        String path,
        List<ObjectNode> entities,
        String cursor,
        Object data,
        long timestamp,
        long duration,
        int count) {

    public static UsergridResponse of(
            String action,
            String application,
            Map<String, List<String>> params,
            String path,
            List<ObjectNode> entities,
            String cursor,
            long startedAtMillis) {
        long now = System.currentTimeMillis();
        long elapsed = Math.max(0L, now - startedAtMillis);
        List<ObjectNode> safeEntities = entities == null ? List.of() : List.copyOf(entities);
        Map<String, List<String>> safeParams = (params == null || params.isEmpty()) ? null : params;
        return new UsergridResponse(
                action,
                application,
                safeParams,
                path,
                safeEntities,
                cursor,
                null,
                now,
                elapsed,
                safeEntities.size());
    }

    /** Returns a copy whose {@code data} member holds a non-entity payload, such as permissions. */
    public UsergridResponse withData(Object newData) {
        return new UsergridResponse(action, application, params, path, entities, cursor, newData,
                timestamp, duration, count);
    }
}
