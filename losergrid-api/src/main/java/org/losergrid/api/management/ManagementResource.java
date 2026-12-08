package org.losergrid.api.management;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.smallrye.common.annotation.RunOnVirtualThread;
import jakarta.inject.Inject;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.DELETE;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.PUT;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;
import java.util.List;
import java.util.UUID;
import org.losergrid.api.auth.Access;
import org.losergrid.api.auth.AuthService;
import org.losergrid.api.auth.Principal;
import org.losergrid.api.auth.RbacService;
import org.losergrid.api.auth.RequestAuth;
import org.losergrid.api.config.CqlStorage;
import org.losergrid.api.config.IndexingPipeline;
import org.losergrid.core.exception.BadRequestException;
import org.losergrid.core.exception.ConflictException;
import org.losergrid.core.exception.ForbiddenException;
import org.losergrid.core.exception.NotFoundException;
import org.losergrid.core.model.Application;
import org.losergrid.core.model.CollectionNames;
import org.losergrid.core.model.Organization;
import org.losergrid.indexer.SolrEntityIndexer;
import org.losergrid.storage.cql.AuthRepository.AdminUser;
import org.losergrid.storage.cql.AuthRepository.OwnerType;

/**
 * Tenant administration endpoints for organizations and applications.
 */
@Path("/management")
@Produces(MediaType.APPLICATION_JSON)
@RunOnVirtualThread
public class ManagementResource {

    private final CqlStorage storage;
    private final IndexingPipeline indexing;
    private final ObjectMapper mapper;
    private final AuthService auth;
    private final RbacService rbac;
    private final RequestAuth requestAuth;

    @Inject
    public ManagementResource(CqlStorage storage, IndexingPipeline indexing, ObjectMapper mapper,
                              AuthService auth, RbacService rbac, RequestAuth requestAuth) {
        this.storage = storage;
        this.indexing = indexing;
        this.mapper = mapper;
        this.auth = auth;
        this.rbac = rbac;
        this.requestAuth = requestAuth;
    }

    /**
     * Creates an organization. With {@code username} and {@code password} it also creates the
     * organization's first admin user (Usergrid signup); otherwise a calling admin becomes the
     * organization's admin.
     */
    /**
     * Changes an admin user's password (Usergrid's {@code PUT /management/users/{username}/password}).
     * Admins change their own password and must supply {@code oldpassword}; the system
     * administrator may change anyone's without it.
     */
    @PUT
    @Path("/users/{username}/password")
    @Consumes(MediaType.APPLICATION_JSON)
    @Access(Access.Level.ADMIN)
    public ObjectNode changeAdminPassword(@PathParam("username") String username, JsonNode body) {
        long started = System.currentTimeMillis();
        ObjectNode input = requireObject(body);
        Principal caller = requestAuth.principal();
        String target = username.trim().toLowerCase(java.util.Locale.ROOT);
        boolean self = caller.username() != null && caller.username().equalsIgnoreCase(target);
        if (!self && !caller.sysadmin()) {
            throw new ForbiddenException("forbidden", "Only the system administrator may change another admin's password");
        }
        AdminUser admin = storage.auth().findAdminUser(target)
                .orElseThrow(() -> new NotFoundException("user_not_found", "Admin user not found"));
        String newPassword = input.path("newpassword").asText("");
        if (newPassword.isBlank()) {
            throw new BadRequestException("invalid_request", "'newpassword' is required");
        }
        if (!caller.sysadmin()) {
            String oldPassword = input.path("oldpassword").asText("");
            if (oldPassword.isEmpty() || !auth.hasher().verify(oldPassword, admin.passwordHash())) {
                throw new BadRequestException("invalid_grant", "Old password is not correct");
            }
        }
        storage.auth().updateAdminPassword(admin.username(), auth.hasher().hash(newPassword));
        ObjectNode data = mapper.createObjectNode();
        data.put("username", admin.username());
        return envelope("put", started, data);
    }

    @POST
    @Path("/organizations")
    @Consumes(MediaType.APPLICATION_JSON)
    @Access(Access.Level.ORG_CREATE)
    public ObjectNode createOrganization(JsonNode body) {
        long started = System.currentTimeMillis();
        ObjectNode obj = requireObject(body);
        String name = textField(obj, "organization");
        if (name == null) {
            name = textField(obj, "name");
        }
        if (name == null || name.isBlank()) {
            throw new BadRequestException("invalid_name",
                    "Request body must contain 'organization' or 'name'");
        }
        String orgName = CollectionNames.normalizeOrgName(name);
        if (storage.tenants().findOrganization(orgName).isPresent()) {
            throw new ConflictException("organization_exists", "Organization '" + orgName + "' already exists");
        }

        AdminUser owner = null;
        String username = textField(obj, "username");
        if (username != null && !username.isBlank()) {
            owner = auth.createAdminUser(username, textField(obj, "email"), textField(obj, "name"),
                    textField(obj, "password"));
        }
        Organization org = storage.tenants().createOrganization(orgName);
        Principal caller = requestAuth.principal();
        if (owner != null) {
            storage.auth().addOrgAdmin(org.name(), owner.username());
        } else if (caller.type() == Principal.Type.ADMIN && !caller.sysadmin()) {
            storage.auth().addOrgAdmin(org.name(), caller.username());
        }

        ObjectNode data = mapper.createObjectNode();
        data.set("organization", orgJson(org));
        if (owner != null) {
            data.set("owner", auth.adminJson(owner));
        }
        return envelope("post", started, data);
    }

    @GET
    @Path("/organizations")
    @Access(Access.Level.SYSADMIN)
    public ObjectNode listOrganizations() {
        long started = System.currentTimeMillis();
        List<Organization> orgs = storage.tenants().listOrganizations();
        ArrayNode arr = mapper.createArrayNode();
        for (Organization org : orgs) {
            arr.add(orgJson(org));
        }
        ObjectNode data = mapper.createObjectNode();
        data.set("organizations", arr);
        return envelope("get", started, data);
    }

    @GET
    @Path("/organizations/{org}")
    @Access(Access.Level.ORG_ADMIN)
    public ObjectNode getOrganization(@PathParam("org") String orgName) {
        long started = System.currentTimeMillis();
        Organization org = storage.tenants().findOrganization(orgName)
                .orElseThrow(() -> new NotFoundException("organization_not_found",
                        "Organization '" + orgName + "' not found"));
        ObjectNode data = mapper.createObjectNode();
        data.set("organization", orgJson(org));
        return envelope("get", started, data);
    }

    @POST
    @Path("/orgs/{org}/apps")
    @Consumes(MediaType.APPLICATION_JSON)
    @Access(Access.Level.ORG_ADMIN)
    public ObjectNode createAppShort(@PathParam("org") String orgName, JsonNode body) {
        return createApp(orgName, body);
    }

    @POST
    @Path("/organizations/{org}/apps")
    @Consumes(MediaType.APPLICATION_JSON)
    @Access(Access.Level.ORG_ADMIN)
    public ObjectNode createApp(@PathParam("org") String orgName, JsonNode body) {
        long started = System.currentTimeMillis();
        ObjectNode obj = requireObject(body);
        String appName = textField(obj, "name");
        if (appName == null || appName.isBlank()) {
            throw new BadRequestException("invalid_name", "Request body must contain 'name'");
        }
        Application app = storage.tenants().createApplication(orgName, appName);
        if (auth.enabled()) {
            rbac.ensureBuiltInRoles(app);
        }

        ObjectNode data = mapper.createObjectNode();
        data.set("application", appJson(app));
        return envelope("post", started, data);
    }

    @GET
    @Path("/orgs/{org}/apps")
    @Access(Access.Level.ORG_ADMIN)
    public ObjectNode listAppsShort(@PathParam("org") String orgName) {
        return listApps(orgName);
    }

    @GET
    @Path("/organizations/{org}/apps")
    @Access(Access.Level.ORG_ADMIN)
    public ObjectNode listApps(@PathParam("org") String orgName) {
        long started = System.currentTimeMillis();
        List<Application> apps = storage.tenants().listApplications(orgName);
        ArrayNode arr = mapper.createArrayNode();
        for (Application app : apps) {
            arr.add(appJson(app));
        }
        ObjectNode data = mapper.createObjectNode();
        data.set("applications", arr);
        return envelope("get", started, data);
    }

    @GET
    @Path("/orgs/{org}/apps/{app}")
    @Access(Access.Level.ORG_ADMIN)
    public ObjectNode getAppShort(@PathParam("org") String orgName, @PathParam("app") String appName) {
        return getApp(orgName, appName);
    }

    @GET
    @Path("/organizations/{org}/apps/{app}")
    @Access(Access.Level.ORG_ADMIN)
    public ObjectNode getApp(@PathParam("org") String orgName, @PathParam("app") String appName) {
        long started = System.currentTimeMillis();
        Application app = storage.tenants().findApplication(orgName, appName)
                .orElseThrow(() -> new NotFoundException("application_not_found",
                        "Application '" + orgName + "/" + appName + "' not found"));
        ObjectNode data = mapper.createObjectNode();
        data.set("application", appJson(app));
        return envelope("get", started, data);
    }

    @POST
    @Path("/apps/{id}/reindex")
    @Access(Access.Level.ORG_ADMIN)
    public ObjectNode reindexApp(@PathParam("id") String rawAppId) {
        long started = System.currentTimeMillis();
        UUID appId;
        try {
            appId = UUID.fromString(rawAppId);
        } catch (IllegalArgumentException e) {
            throw new BadRequestException("invalid_app_id", "Invalid application UUID: " + rawAppId);
        }

        storage.tenants().findApplicationById(appId)
                .orElseThrow(() -> new NotFoundException("application_not_found",
                        "Application '" + appId + "' not found"));

        SolrEntityIndexer.ReindexResult result = indexing.reindexApp(appId);
        ObjectNode reindexNode = mapper.createObjectNode();
        reindexNode.put("appId", result.appId().toString());
        reindexNode.put("collections", result.collections());
        reindexNode.put("indexed", result.indexed());
        reindexNode.put("durationMs", result.durationMs());

        ObjectNode data = mapper.createObjectNode();
        data.set("reindex", reindexNode);
        return envelope("post", started, data);
    }

    // ---- Admin users -------------------------------------------------------------------------

    /** Returns the calling admin user and its organizations. */
    @GET
    @Path("/users/me")
    @Access(Access.Level.ADMIN)
    public ObjectNode me() {
        long started = System.currentTimeMillis();
        Principal caller = requestAuth.principal();
        AdminUser admin = storage.auth().findAdminUser(caller.username())
                .orElseThrow(() -> new NotFoundException("user_not_found", "Admin user not found"));
        ObjectNode data = mapper.createObjectNode();
        data.set("user", auth.adminJson(admin));
        return envelope("get", started, data);
    }

    @POST
    @Path("/orgs/{org}/users")
    @Consumes(MediaType.APPLICATION_JSON)
    @Access(Access.Level.ORG_ADMIN)
    public ObjectNode addOrgAdminShort(@PathParam("org") String orgName, JsonNode body) {
        return addOrgAdmin(orgName, body);
    }

    /**
     * Adds an admin to an organization. With a {@code password} a new admin user is created;
     * without one the named admin user must already exist.
     */
    @POST
    @Path("/organizations/{org}/users")
    @Consumes(MediaType.APPLICATION_JSON)
    @Access(Access.Level.ORG_ADMIN)
    public ObjectNode addOrgAdmin(@PathParam("org") String orgName, JsonNode body) {
        long started = System.currentTimeMillis();
        Organization org = requireOrg(orgName);
        ObjectNode obj = requireObject(body);
        String username = textField(obj, "username");
        if (username == null || username.isBlank()) {
            throw new BadRequestException("invalid_request", "Request body must contain 'username'");
        }
        String password = textField(obj, "password");
        AdminUser admin = password != null
                ? auth.createAdminUser(username, textField(obj, "email"), textField(obj, "name"), password)
                : storage.auth().findAdminUser(username)
                        .orElseThrow(() -> new NotFoundException("user_not_found",
                                "Admin user '" + username + "' not found"));
        storage.auth().addOrgAdmin(org.name(), admin.username());
        ObjectNode data = mapper.createObjectNode();
        data.set("user", auth.adminJson(admin));
        return envelope("post", started, data);
    }

    @GET
    @Path("/orgs/{org}/users")
    @Access(Access.Level.ORG_ADMIN)
    public ObjectNode listOrgAdminsShort(@PathParam("org") String orgName) {
        return listOrgAdmins(orgName);
    }

    @GET
    @Path("/organizations/{org}/users")
    @Access(Access.Level.ORG_ADMIN)
    public ObjectNode listOrgAdmins(@PathParam("org") String orgName) {
        long started = System.currentTimeMillis();
        Organization org = requireOrg(orgName);
        ArrayNode arr = mapper.createArrayNode();
        for (String username : storage.auth().listOrgAdmins(org.name())) {
            storage.auth().findAdminUser(username).ifPresent(u -> arr.add(auth.adminJson(u)));
        }
        ObjectNode data = mapper.createObjectNode();
        data.set("users", arr);
        return envelope("get", started, data);
    }

    @DELETE
    @Path("/orgs/{org}/users/{username}")
    @Access(Access.Level.ORG_ADMIN)
    public ObjectNode removeOrgAdmin(@PathParam("org") String orgName, @PathParam("username") String username) {
        long started = System.currentTimeMillis();
        Organization org = requireOrg(orgName);
        storage.auth().removeOrgAdmin(org.name(), username);
        return envelope("delete", started, mapper.createObjectNode());
    }

    // ---- Client credentials ------------------------------------------------------------------

    @POST
    @Path("/orgs/{org}/credentials")
    @Access(Access.Level.ORG_ADMIN)
    public ObjectNode rotateOrgCredentialsShort(@PathParam("org") String orgName) {
        return rotateOrgCredentials(orgName);
    }

    /** Generates new organization client credentials. The secret is shown only in this response. */
    @POST
    @Path("/organizations/{org}/credentials")
    @Access(Access.Level.ORG_ADMIN)
    public ObjectNode rotateOrgCredentials(@PathParam("org") String orgName) {
        long started = System.currentTimeMillis();
        Organization org = requireOrg(orgName);
        return credentialsEnvelope(started, auth.rotateClientCredentials(OwnerType.ORG, org.name(), null));
    }

    @GET
    @Path("/orgs/{org}/credentials")
    @Access(Access.Level.ORG_ADMIN)
    public ObjectNode getOrgCredentials(@PathParam("org") String orgName) {
        long started = System.currentTimeMillis();
        Organization org = requireOrg(orgName);
        return clientIdsEnvelope(started, storage.auth().listClientIds(OwnerType.ORG, org.name(), null));
    }

    @POST
    @Path("/orgs/{org}/apps/{app}/credentials")
    @Access(Access.Level.ORG_ADMIN)
    public ObjectNode rotateAppCredentialsShort(@PathParam("org") String orgName, @PathParam("app") String appName) {
        return rotateAppCredentials(orgName, appName);
    }

    /** Generates new application client credentials. The secret is shown only in this response. */
    @POST
    @Path("/organizations/{org}/apps/{app}/credentials")
    @Access(Access.Level.ORG_ADMIN)
    public ObjectNode rotateAppCredentials(@PathParam("org") String orgName, @PathParam("app") String appName) {
        long started = System.currentTimeMillis();
        Application app = requireApp(orgName, appName);
        return credentialsEnvelope(started, auth.rotateClientCredentials(OwnerType.APP, app.orgName(), app.id()));
    }

    @GET
    @Path("/orgs/{org}/apps/{app}/credentials")
    @Access(Access.Level.ORG_ADMIN)
    public ObjectNode getAppCredentials(@PathParam("org") String orgName, @PathParam("app") String appName) {
        long started = System.currentTimeMillis();
        Application app = requireApp(orgName, appName);
        return clientIdsEnvelope(started, storage.auth().listClientIds(OwnerType.APP, app.orgName(), app.id()));
    }

    private ObjectNode credentialsEnvelope(long started, AuthService.NewCredential cred) {
        ObjectNode creds = mapper.createObjectNode();
        creds.put("client_id", cred.clientId());
        creds.put("client_secret", cred.clientSecret());
        ObjectNode data = mapper.createObjectNode();
        data.set("credentials", creds);
        return envelope("post", started, data);
    }

    private ObjectNode clientIdsEnvelope(long started, List<String> clientIds) {
        ObjectNode creds = mapper.createObjectNode();
        creds.put("client_id", clientIds.isEmpty() ? null : clientIds.getFirst());
        ObjectNode data = mapper.createObjectNode();
        data.set("credentials", creds);
        return envelope("get", started, data);
    }

    private Organization requireOrg(String orgName) {
        return storage.tenants().findOrganization(orgName)
                .orElseThrow(() -> new NotFoundException("organization_not_found",
                        "Organization '" + orgName + "' not found"));
    }

    private Application requireApp(String orgName, String appName) {
        return storage.tenants().findApplication(orgName, appName)
                .orElseThrow(() -> new NotFoundException("application_not_found",
                        "Application '" + orgName + "/" + appName + "' not found"));
    }

    private ObjectNode orgJson(Organization org) {
        ObjectNode node = mapper.createObjectNode();
        node.put("uuid", org.id().toString());
        node.put("name", org.name());
        node.put("created", org.createdAt().toEpochMilli());
        return node;
    }

    private ObjectNode appJson(Application app) {
        ObjectNode node = mapper.createObjectNode();
        node.put("uuid", app.id().toString());
        node.put("orgName", app.orgName());
        node.put("name", app.name());
        node.put("created", app.createdAt().toEpochMilli());
        return node;
    }

    private ObjectNode envelope(String action, long startedAtMillis, ObjectNode data) {
        long now = System.currentTimeMillis();
        ObjectNode root = mapper.createObjectNode();
        root.put("action", action);
        root.put("status", "ok");
        root.put("timestamp", now);
        root.put("duration", Math.max(0L, now - startedAtMillis));
        root.set("data", data);
        return root;
    }

    private static ObjectNode requireObject(JsonNode body) {
        if (body == null || !body.isObject()) {
            throw new BadRequestException("invalid_request", "Request body must be a JSON object");
        }
        return (ObjectNode) body;
    }

    private static String textField(ObjectNode obj, String field) {
        JsonNode node = obj.get(field);
        return (node != null && node.isTextual()) ? node.asText() : null;
    }
}
