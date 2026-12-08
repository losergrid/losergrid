package org.losergrid.api.auth;

import com.fasterxml.jackson.databind.JsonNode;
import jakarta.ws.rs.core.MultivaluedMap;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.HashMap;
import java.util.Map;
import org.losergrid.core.exception.BadRequestException;

/**
 * OAuth 2.0 token request parameters from a JSON body (Usergrid style) or a form body
 * (RFC 6749), with client credentials optionally in an HTTP Basic header.
 */
public record TokenRequest(Map<String, String> params) {

    public static TokenRequest fromJson(JsonNode body, String authorization) {
        if (body == null || !body.isObject()) {
            throw new BadRequestException("invalid_request", "Request body must be a JSON object");
        }
        Map<String, String> map = new HashMap<>();
        body.fields().forEachRemaining(e -> {
            if (e.getValue().isValueNode() && !e.getValue().isNull()) {
                map.put(e.getKey(), e.getValue().asText());
            }
        });
        return withBasic(map, authorization);
    }

    public static TokenRequest fromForm(MultivaluedMap<String, String> form, String authorization) {
        Map<String, String> map = new HashMap<>();
        if (form != null) {
            form.forEach((k, v) -> {
                if (v != null && !v.isEmpty()) {
                    map.put(k, v.getFirst());
                }
            });
        }
        return withBasic(map, authorization);
    }

    private static TokenRequest withBasic(Map<String, String> map, String authorization) {
        if (authorization != null && authorization.regionMatches(true, 0, "Basic ", 0, 6)) {
            try {
                String decoded = new String(Base64.getDecoder().decode(authorization.substring(6).trim()),
                        StandardCharsets.UTF_8);
                int colon = decoded.indexOf(':');
                if (colon > 0) {
                    map.putIfAbsent("client_id", decoded.substring(0, colon));
                    map.putIfAbsent("client_secret", decoded.substring(colon + 1));
                }
            } catch (IllegalArgumentException e) {
                throw new BadRequestException("invalid_request", "Malformed Basic authorization header");
            }
        }
        return new TokenRequest(Map.copyOf(map));
    }

    public String get(String name) {
        return params.get(name);
    }

    public String grantType() {
        String grant = params.get("grant_type");
        if (grant == null || grant.isBlank()) {
            throw new BadRequestException("invalid_request", "Parameter 'grant_type' is required");
        }
        return grant;
    }

    public static BadRequestException unsupported(String grant) {
        return new BadRequestException("unsupported_grant_type", "Unsupported grant_type '" + grant + "'");
    }
}
