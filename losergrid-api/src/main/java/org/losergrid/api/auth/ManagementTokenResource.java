package org.losergrid.api.auth;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.vertx.core.http.HttpServerRequest;
import io.smallrye.common.annotation.RunOnVirtualThread;
import jakarta.inject.Inject;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.HeaderParam;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.HttpHeaders;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.MultivaluedMap;

/** {@code POST /management/token}: tokens for admin users and organization clients. */
@Path("/management/token")
@Produces(MediaType.APPLICATION_JSON)
@Access(Access.Level.PUBLIC)
@RunOnVirtualThread
public class ManagementTokenResource {

    private final AuthService auth;
    private final AuthRateLimiter limiter;
    private final ObjectMapper mapper;

    @Inject
    public ManagementTokenResource(AuthService auth, AuthRateLimiter limiter, ObjectMapper mapper) {
        this.auth = auth;
        this.limiter = limiter;
        this.mapper = mapper;
    }

    @POST
    @Consumes(MediaType.APPLICATION_JSON)
    public ObjectNode tokenJson(@HeaderParam(HttpHeaders.AUTHORIZATION) String authorization, JsonNode body,
                                @Context HttpServerRequest request) {
        return token(TokenRequest.fromJson(body, authorization), request);
    }

    @POST
    @Consumes(MediaType.APPLICATION_FORM_URLENCODED)
    public ObjectNode tokenForm(@HeaderParam(HttpHeaders.AUTHORIZATION) String authorization,
                                MultivaluedMap<String, String> form, @Context HttpServerRequest request) {
        return token(TokenRequest.fromForm(form, authorization), request);
    }

    @POST
    @Path("/revoke")
    @Consumes(MediaType.APPLICATION_JSON)
    public ObjectNode revokeJson(@HeaderParam(HttpHeaders.AUTHORIZATION) String authorization, JsonNode body) {
        auth.revoke(TokenRequest.fromJson(body, authorization).get("token"));
        return ok();
    }

    @POST
    @Path("/revoke")
    @Consumes(MediaType.APPLICATION_FORM_URLENCODED)
    public ObjectNode revokeForm(@HeaderParam(HttpHeaders.AUTHORIZATION) String authorization,
                                 MultivaluedMap<String, String> form) {
        auth.revoke(TokenRequest.fromForm(form, authorization).get("token"));
        return ok();
    }

    private ObjectNode token(TokenRequest req, HttpServerRequest request) {
        String grant = req.grantType();
        String ip = limiter.clientIp(request);
        return switch (grant) {
            case "password" -> limiter.guard(ip, "mgmt:user:" + req.get("username"),
                    () -> auth.adminPasswordGrant(req.get("username"), req.get("password")));
            case "client_credentials" -> limiter.guard(ip, "mgmt:client:" + req.get("client_id"),
                    () -> auth.managementClientGrant(req.get("client_id"), req.get("client_secret")));
            case "refresh_token" -> limiter.guard(ip, null, () -> auth.refreshGrant(req.get("refresh_token"), null));
            default -> throw TokenRequest.unsupported(grant);
        };
    }

    private ObjectNode ok() {
        ObjectNode node = mapper.createObjectNode();
        node.put("action", "revoke");
        node.put("status", "ok");
        node.put("timestamp", System.currentTimeMillis());
        return node;
    }
}
