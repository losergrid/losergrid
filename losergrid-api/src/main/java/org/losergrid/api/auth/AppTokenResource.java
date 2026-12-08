package org.losergrid.api.auth;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.smallrye.common.annotation.RunOnVirtualThread;
import jakarta.inject.Inject;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.HeaderParam;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.HttpHeaders;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.MultivaluedMap;
import org.losergrid.api.config.CqlStorage;
import org.losergrid.core.exception.NotFoundException;
import org.losergrid.core.model.Application;
import org.losergrid.core.model.Entity;

/** {@code POST /{org}/{app}/token}: tokens for app users and app (or org) clients. */
@Path("/{org}/{app}/token")
@Produces(MediaType.APPLICATION_JSON)
@Access(Access.Level.PUBLIC)
@RunOnVirtualThread
public class AppTokenResource {

    private final AuthService auth;
    private final CqlStorage storage;
    private final ObjectMapper mapper;

    @Inject
    public AppTokenResource(AuthService auth, CqlStorage storage, ObjectMapper mapper) {
        this.auth = auth;
        this.storage = storage;
        this.mapper = mapper;
    }

    @POST
    @Consumes(MediaType.APPLICATION_JSON)
    public ObjectNode tokenJson(@PathParam("org") String org, @PathParam("app") String app,
                                @HeaderParam(HttpHeaders.AUTHORIZATION) String authorization, JsonNode body) {
        return token(resolveApp(org, app), TokenRequest.fromJson(body, authorization));
    }

    @POST
    @Consumes(MediaType.APPLICATION_FORM_URLENCODED)
    public ObjectNode tokenForm(@PathParam("org") String org, @PathParam("app") String app,
                                @HeaderParam(HttpHeaders.AUTHORIZATION) String authorization,
                                MultivaluedMap<String, String> form) {
        return token(resolveApp(org, app), TokenRequest.fromForm(form, authorization));
    }

    @POST
    @Path("/revoke")
    @Consumes(MediaType.APPLICATION_JSON)
    public ObjectNode revokeJson(@PathParam("org") String org, @PathParam("app") String app,
                                 @HeaderParam(HttpHeaders.AUTHORIZATION) String authorization, JsonNode body) {
        resolveApp(org, app);
        auth.revoke(TokenRequest.fromJson(body, authorization).get("token"));
        return ok();
    }

    @POST
    @Path("/revoke")
    @Consumes(MediaType.APPLICATION_FORM_URLENCODED)
    public ObjectNode revokeForm(@PathParam("org") String org, @PathParam("app") String app,
                                 @HeaderParam(HttpHeaders.AUTHORIZATION) String authorization,
                                 MultivaluedMap<String, String> form) {
        resolveApp(org, app);
        auth.revoke(TokenRequest.fromForm(form, authorization).get("token"));
        return ok();
    }

    private ObjectNode token(Application app, TokenRequest req) {
        String grant = req.grantType();
        return switch (grant) {
            case "password" -> {
                String username = req.get("username");
                Entity user = username == null || username.isBlank() ? null
                        : storage.entities().findByIdOrName(app.id(), "users", username).orElse(null);
                yield auth.userPasswordGrant(app, user, req.get("password"), req.get("ttl"));
            }
            case "client_credentials" -> auth.appClientGrant(app, req.get("client_id"), req.get("client_secret"), req.get("ttl"));
            case "refresh_token" -> auth.refreshGrant(req.get("refresh_token"), app);
            default -> throw TokenRequest.unsupported(grant);
        };
    }

    private Application resolveApp(String org, String app) {
        return storage.tenants().findApplication(org, app)
                .orElseThrow(() -> new NotFoundException("application_not_found",
                        "Application '" + org + "/" + app + "' not found"));
    }

    private ObjectNode ok() {
        ObjectNode node = mapper.createObjectNode();
        node.put("action", "revoke");
        node.put("status", "ok");
        node.put("timestamp", System.currentTimeMillis());
        return node;
    }
}
