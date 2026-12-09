package org.losergrid.api.entity;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.smallrye.common.annotation.RunOnVirtualThread;
import jakarta.inject.Inject;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.DELETE;
import jakarta.ws.rs.DefaultValue;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.HeaderParam;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.PUT;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.HttpHeaders;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.StreamingOutput;
import jakarta.ws.rs.core.UriInfo;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;
import org.jboss.resteasy.reactive.RestForm;
import org.jboss.resteasy.reactive.multipart.FileUpload;
import org.losergrid.api.activity.ActivityService;
import org.losergrid.api.asset.AssetStore;
import org.losergrid.api.auth.Access;
import org.losergrid.api.auth.AuthService;
import org.losergrid.api.auth.Principal;
import org.losergrid.api.auth.RbacService;
import org.losergrid.api.auth.RequestAuth;
import org.losergrid.api.config.CqlStorage;
import org.losergrid.api.config.IndexingPipeline;
import org.losergrid.api.query.QlQueryService;
import org.losergrid.core.api.UsergridResponse;
import org.losergrid.core.auth.BuiltInRoles;
import org.losergrid.core.exception.BadRequestException;
import org.losergrid.core.exception.NotFoundException;
import org.losergrid.core.model.Application;
import org.losergrid.core.model.CollectionNames;
import org.losergrid.core.model.Entity;
import org.losergrid.core.model.GraphEdge;
import org.losergrid.core.model.Page;
import org.losergrid.ql.QueryScope;
import org.losergrid.storage.cql.RbacRepository;
import software.amazon.awssdk.core.ResponseInputStream;
import software.amazon.awssdk.services.s3.model.GetObjectResponse;

/**
 * Application data plane: CRUD for schemaless collections, graph connections, binary assets,
 * and the RBAC sub-resources of {@code /users}, {@code /groups} and {@code /roles}.
 */
@Path("/{org}/{app}/{collection}")
@Produces(MediaType.APPLICATION_JSON)
@Access(Access.Level.APP_DATA)
@RunOnVirtualThread
public class EntityResource {

    /** Server-managed property holding a binary asset's metadata. */
    static final String FILE_METADATA = "file-metadata";

    private final CqlStorage storage;
    private final IndexingPipeline indexing;
    private final QlQueryService qlQueryService;
    private final ObjectMapper mapper;
    private final AuthService auth;
    private final RbacService rbacService;
    private final AssetStore assets;
    private final ActivityService activities;
    private final RequestAuth requestAuth;

    @Inject
    public EntityResource(
            CqlStorage storage,
            IndexingPipeline indexing,
            QlQueryService qlQueryService,
            ObjectMapper mapper,
            AuthService auth,
            RbacService rbacService,
            AssetStore assets,
            ActivityService activities,
            RequestAuth requestAuth) {
        this.storage = storage;
        this.indexing = indexing;
        this.qlQueryService = qlQueryService;
        this.mapper = mapper;
        this.auth = auth;
        this.rbacService = rbacService;
        this.assets = assets;
        this.activities = activities;
        this.requestAuth = requestAuth;
    }

    // ---- Entity CRUD -------------------------------------------------------------------------

    @POST
    @Consumes(MediaType.APPLICATION_JSON)
    public UsergridResponse create(
            @PathParam("org") String orgName,
            @PathParam("app") String appName,
            @PathParam("collection") String rawCollection,
            @QueryParam("sync") @DefaultValue("false") boolean sync,
            JsonNode body) {
        long started = System.currentTimeMillis();
        Application app = resolveApp(orgName, appName);
        String collection = collectionOf(app, rawCollection);

        List<ObjectNode> inputs = extractInputs(body);
        List<ObjectNode> created = new ArrayList<>(inputs.size());
        for (ObjectNode raw : inputs) {
            ObjectNode input = raw.deepCopy();
            input.remove(FILE_METADATA);
            String password = takePassword(collection, input);
            if ("users".equals(collection) && !input.has("activated")) {
                input.put("activated", true);   // Usergrid marks users active unless activation is required
            }
            if ("roles".equals(collection)) {
                if (!input.hasNonNull("name") || input.get("name").asText().isBlank()) {
                    throw new BadRequestException("invalid_request", "A role must have a 'name'");
                }
                // Role names are case-insensitive keys for permissions and assignments.
                input.put("name", RbacRepository.roleName(input.get("name").asText()));
            }
            Entity entity = storage.entities().create(app.id(), collection, input);
            if (password != null) {
                auth.setUserPassword(app.id(), entity.uuid(), password);
            }
            indexing.publishUpsert(app.id(), collection, entity.uuid(), entity.version(), sync);
            created.add(entity.toUsergridJson(mapper));
        }

        return UsergridResponse.of(
                "post",
                app.id().toString(),
                null,
                "/" + collection,
                created,
                null,
                started);
    }

    /**
     * Usergrid's {@code PUT /{collection}}. Without {@code ql} it creates the entity, like
     * {@code POST} (SDKs save a new entity this way). With {@code ql} it updates the entities the
     * query matches (up to {@code limit}, default 10) with the body.
     */
    @PUT
    @Consumes(MediaType.APPLICATION_JSON)
    public UsergridResponse putToCollection(
            @PathParam("org") String orgName,
            @PathParam("app") String appName,
            @PathParam("collection") String rawCollection,
            @QueryParam("sync") @DefaultValue("false") boolean sync,
            @QueryParam("ql") String ql,
            @QueryParam("limit") @DefaultValue("10") int limit,
            JsonNode body) {
        if (ql == null || ql.isBlank()) {
            return create(orgName, appName, rawCollection, sync, body);
        }
        long started = System.currentTimeMillis();
        Application app = resolveApp(orgName, appName);
        String collection = collectionOf(app, rawCollection);
        List<ObjectNode> updated = new ArrayList<>();
        for (ObjectNode match : matches(app, collection, ql, limit)) {
            updated.add(update(orgName, appName, rawCollection, match.get("uuid").asText(), sync, body)
                    .entities().getFirst());
        }
        return UsergridResponse.of("put", app.id().toString(), null, "/" + collection, updated, null, started);
    }

    /**
     * Usergrid's {@code DELETE /{collection}?ql=...}: deletes the entities the query matches (up to
     * {@code limit}, default 10). A query is required, so a bare DELETE never empties a collection.
     */
    @DELETE
    public UsergridResponse deleteByQuery(
            @PathParam("org") String orgName,
            @PathParam("app") String appName,
            @PathParam("collection") String rawCollection,
            @QueryParam("sync") @DefaultValue("false") boolean sync,
            @QueryParam("ql") String ql,
            @QueryParam("limit") @DefaultValue("10") int limit) {
        if (ql == null || ql.isBlank()) {
            throw new BadRequestException("invalid_request", "DELETE on a collection needs a 'ql' query");
        }
        long started = System.currentTimeMillis();
        Application app = resolveApp(orgName, appName);
        String collection = collectionOf(app, rawCollection);
        List<ObjectNode> deleted = new ArrayList<>();
        for (ObjectNode match : matches(app, collection, ql, limit)) {
            deleted.add(delete(orgName, appName, rawCollection, match.get("uuid").asText(), sync)
                    .entities().getFirst());
        }
        return UsergridResponse.of("delete", app.id().toString(), null, "/" + collection, deleted, null, started);
    }

    private List<ObjectNode> matches(Application app, String collection, String ql, int limit) {
        return qlQueryService.execute(ql, QueryScope.collection(app.id(), collection), limit, null).items();
    }

    @GET
    public UsergridResponse list(
            @PathParam("org") String orgName,
            @PathParam("app") String appName,
            @PathParam("collection") String rawCollection,
            @QueryParam("ql") String ql,
            @QueryParam("limit") @DefaultValue("10") int limit,
            @QueryParam("cursor") String cursor,
            @Context UriInfo uriInfo) {
        long started = System.currentTimeMillis();
        Application app = resolveApp(orgName, appName);
        String collection = collectionOf(app, rawCollection);

        Page<ObjectNode> page = executeQlOrCql(
                ql,
                QueryScope.collection(app.id(), collection),
                limit,
                cursor,
                () -> storage.entities().listCollection(app.id(), collection, limit, cursor));

        return UsergridResponse.of(
                "get",
                app.id().toString(),
                publicParams(uriInfo),
                "/" + collection,
                page.items(),
                page.cursor(),
                started);
    }

    /**
     * Returns the entity as JSON, or its binary asset when the caller asks for it with
     * {@code ?download=true} or an {@code Accept} header that does not accept JSON.
     */
    @GET
    @Path("/{idOrName}")
    @Produces(MediaType.WILDCARD)
    public Response getOne(
            @PathParam("org") String orgName,
            @PathParam("app") String appName,
            @PathParam("collection") String rawCollection,
            @PathParam("idOrName") String idOrName,
            @QueryParam("download") @DefaultValue("false") boolean download,
            @HeaderParam(HttpHeaders.ACCEPT) String accept) {
        long started = System.currentTimeMillis();
        Application app = resolveApp(orgName, appName);
        String collection = collectionOf(app, rawCollection);
        Entity entity = requireEntity(app, collection, resolveMe(collection, idOrName));

        if (download || wantsBinary(accept)) {
            return downloadAsset(app, entity);
        }

        ObjectNode json = entity.toUsergridJson(mapper);
        addConnectionMetadata(app, entity, json);
        UsergridResponse body = UsergridResponse.of(
                "get",
                app.id().toString(),
                null,
                "users".equals(collection) && "me".equals(idOrName) ? "/users" : "/" + collection + "/" + entity.uuid(),
                List.of(json),
                null,
                started);
        return Response.ok(body, MediaType.APPLICATION_JSON_TYPE).build();
    }

    /**
     * Usergrid's {@code /users/me}: the app user the access token was issued to. Other callers
     * (anonymous, admins, clients) have no user, so they get the same 401 or 400 Usergrid sends.
     */
    private String resolveMe(String collection, String idOrName) {
        if (!"users".equals(collection) || !"me".equals(idOrName)) {
            return idOrName;
        }
        Principal principal = requestAuth.principal();
        if (principal.type() == Principal.Type.USER) {
            return principal.subjectId();
        }
        // Reached only when the caller may read /users; there is just no user to return.
        throw new NotFoundException("service_resource_not_found", "The access token does not belong to an app user");
    }

    /**
     * Usergrid describes an entity listed through a connection by its place in the graph: the
     * metadata path is the connection path, and the reverse link hangs off it. For {@code GET
     * /dishes/A/likes} each entity B gets {@code path=/dishes/A/likes/B} and
     * {@code connecting.likes=/dishes/A/likes/B/connecting/likes}; for {@code GET
     * /dishes/B/connecting/likes} each A gets {@code path=/dishes/B/connecting/A} and
     * {@code connections.likes=/dishes/B/connecting/A/likes}. SDKs read these links.
     */
    private static void decorateConnected(List<ObjectNode> items, String listPath, String verb, boolean incoming) {
        for (ObjectNode item : items) {
            if (!item.hasNonNull("uuid") || !(item.get("metadata") instanceof ObjectNode metadata)) {
                continue;
            }
            String path = listPath + "/" + item.get("uuid").asText();
            if (incoming) {
                // listPath is ".../{dst}/connecting"; the verb comes after the source id.
                metadata.put("path", path);
                metadata.putObject("connections").put(verb, path + "/" + verb);
            } else {
                metadata.put("path", path);
                metadata.putObject("connecting").put(verb, path + "/connecting/" + verb);
            }
        }
    }

    /** Max distinct verbs reported per direction in entity connection metadata. */
    static final int MAX_METADATA_VERBS = 100;

    /** Adds {@code metadata.connections} / {@code metadata.connecting} (omitted when empty). */
    private void addConnectionMetadata(Application app, Entity entity, ObjectNode json) {
        var verbs = storage.graph().listEdgeVerbs(app.id(), entity.uuid(), MAX_METADATA_VERBS);
        JsonNode metadataNode = json.get("metadata");
        if (!(metadataNode instanceof ObjectNode metadata)) {
            return;
        }
        String base = "/" + entity.collection() + "/" + entity.uuid();
        if (!verbs.outgoing().isEmpty()) {
            ObjectNode out = metadata.putObject("connections");
            verbs.outgoing().forEach(v -> out.put(v, base + "/" + v));
        }
        if (!verbs.incoming().isEmpty()) {
            ObjectNode in = metadata.putObject("connecting");
            verbs.incoming().forEach(v -> in.put(v, base + "/connecting/" + v));
        }
    }

    @PUT
    @Path("/{idOrName}")
    @Consumes(MediaType.APPLICATION_JSON)
    public UsergridResponse update(
            @PathParam("org") String orgName,
            @PathParam("app") String appName,
            @PathParam("collection") String rawCollection,
            @PathParam("idOrName") String idOrName,
            @QueryParam("sync") @DefaultValue("false") boolean sync,
            JsonNode body) {
        long started = System.currentTimeMillis();
        Application app = resolveApp(orgName, appName);
        String collection = collectionOf(app, rawCollection);

        if (body == null || !body.isObject()) {
            throw new BadRequestException("invalid_request", "Request body must be a JSON object");
        }
        ObjectNode patch = ((ObjectNode) body).deepCopy();
        patch.remove(FILE_METADATA);
        String password = takePassword(collection, patch);
        if ("roles".equals(collection) && patch.has("name")) {
            Entity role = requireEntity(app, collection, idOrName);
            if (!patch.get("name").asText().equalsIgnoreCase(roleName(role))) {
                throw new BadRequestException("invalid_request", "A role cannot be renamed");
            }
            patch.remove("name");
        }

        if (isNewNamedEntity(app, collection, idOrName)) {
            return createNamed(app, collection, idOrName, patch, password, sync, started);
        }
        Entity updated = storage.entities().update(app.id(), collection, idOrName, patch);
        if (password != null) {
            auth.setUserPassword(app.id(), updated.uuid(), password);
        }
        indexing.publishUpsert(app.id(), collection, updated.uuid(), updated.version(), sync);
        return UsergridResponse.of(
                "put",
                app.id().toString(),
                null,
                "/" + collection + "/" + updated.uuid(),
                List.of(updated.toUsergridJson(mapper)),
                null,
                started);
    }

    /**
     * Usergrid creates the entity when {@code PUT /{collection}/{name}} names one that does not
     * exist yet (SDKs rely on it to save a new entity). Only names count: an unknown UUID is a 404.
     * Roles and groups are created through {@code POST}.
     */
    private boolean isNewNamedEntity(Application app, String collection, String idOrName) {
        if ("roles".equals(collection) || "groups".equals(collection) || idOrName.length() == 36
                && idOrName.chars().filter(c -> c == '-').count() == 4) {
            return false;
        }
        return storage.entities().findByIdOrName(app.id(), collection, idOrName).isEmpty();
    }

    private UsergridResponse createNamed(Application app, String collection, String name, ObjectNode patch,
                                         String password, boolean sync, long started) {
        ObjectNode input = patch.deepCopy();
        String key = CollectionNames.uniqueKeysFor(collection).getFirst();
        if (!input.hasNonNull(key)) {
            input.put(key, name);
        }
        if ("users".equals(collection) && !input.has("activated")) {
            input.put("activated", true);
        }
        Entity created = storage.entities().create(app.id(), collection, input);
        if (password != null) {
            auth.setUserPassword(app.id(), created.uuid(), password);
        }
        indexing.publishUpsert(app.id(), collection, created.uuid(), created.version(), sync);
        return UsergridResponse.of(
                "put",
                app.id().toString(),
                null,
                "/" + collection + "/" + created.uuid(),
                List.of(created.toUsergridJson(mapper)),
                null,
                started);
    }

    /**
     * Stores the request body as the entity's binary asset in S3 under {@code {appId}/{entityId}},
     * and records its {@code file-metadata} on the entity.
     */
    @PUT
    @Path("/{idOrName}")
    @Consumes(MediaType.WILDCARD)
    public UsergridResponse uploadAsset(
            @PathParam("org") String orgName,
            @PathParam("app") String appName,
            @PathParam("collection") String rawCollection,
            @PathParam("idOrName") String idOrName,
            @QueryParam("sync") @DefaultValue("false") boolean sync,
            @HeaderParam(HttpHeaders.CONTENT_TYPE) String contentType,
            @HeaderParam(HttpHeaders.CONTENT_LENGTH) String contentLength,
            InputStream body) {
        long started = System.currentTimeMillis();
        Application app = resolveApp(orgName, appName);
        String collection = collectionOf(app, rawCollection);
        Entity entity = requireEntity(app, collection, idOrName);
        return storeAsset(app, collection, entity, contentType, body, parseLength(contentLength), sync, started);
    }

    /**
     * Usergrid SDK upload to an existing entity: {@code multipart/form-data} with the file in the
     * {@code file} part. Stored exactly like a raw body {@code PUT}.
     */
    @PUT
    @Path("/{idOrName}")
    @Consumes(MediaType.MULTIPART_FORM_DATA)
    public UsergridResponse uploadAssetMultipart(
            @PathParam("org") String orgName,
            @PathParam("app") String appName,
            @PathParam("collection") String rawCollection,
            @PathParam("idOrName") String idOrName,
            @QueryParam("sync") @DefaultValue("false") boolean sync,
            @RestForm("file") FileUpload file) {
        long started = System.currentTimeMillis();
        Application app = resolveApp(orgName, appName);
        String collection = collectionOf(app, rawCollection);
        Entity entity = requireEntity(app, collection, idOrName);
        return storeUpload(app, collection, entity, file, sync, started);
    }

    /**
     * Usergrid SDK upload that creates the entity: {@code multipart/form-data} with the file in
     * the {@code file} part and an optional {@code name} part.
     */
    @POST
    @Consumes(MediaType.MULTIPART_FORM_DATA)
    public UsergridResponse createWithAsset(
            @PathParam("org") String orgName,
            @PathParam("app") String appName,
            @PathParam("collection") String rawCollection,
            @QueryParam("sync") @DefaultValue("false") boolean sync,
            @RestForm("name") String name,
            @RestForm("file") FileUpload file) {
        long started = System.currentTimeMillis();
        Application app = resolveApp(orgName, appName);
        String collection = collectionOf(app, rawCollection);
        if (file == null) {
            throw new BadRequestException("invalid_request", "Multipart body needs a 'file' part");
        }
        ObjectNode input = mapper.createObjectNode();
        if (name != null && !name.isBlank()) {
            input.put("name", name);
        }
        Entity entity = storage.entities().create(app.id(), collection, input);
        indexing.publishUpsert(app.id(), collection, entity.uuid(), entity.version(), sync);
        return storeUpload(app, collection, entity, file, sync, started);
    }

    private UsergridResponse storeUpload(Application app, String collection, Entity entity, FileUpload file,
                                         boolean sync, long started) {
        if (file == null) {
            throw new BadRequestException("invalid_request", "Multipart body needs a 'file' part");
        }
        try (InputStream in = java.nio.file.Files.newInputStream(file.uploadedFile())) {
            return storeAsset(app, collection, entity, file.contentType(), in, file.size(), sync, started);
        } catch (java.io.IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
    }

    private UsergridResponse storeAsset(Application app, String collection, Entity entity, String contentType,
                                        InputStream body, long length, boolean sync, long started) {
        String type = contentType == null || contentType.isBlank()
                ? MediaType.APPLICATION_OCTET_STREAM : contentType;
        AssetStore.Stored stored = assets.put(app.id(), entity.uuid(), type, body, length);

        ObjectNode meta = mapper.createObjectNode();
        meta.put("content-type", type);
        meta.put("content-length", stored.contentLength());
        meta.put("checksum", stored.checksum());
        if (stored.etag() != null) {
            meta.put("etag", stored.etag());
        }
        meta.put("last-modified", System.currentTimeMillis());
        ObjectNode patch = mapper.createObjectNode();
        patch.set(FILE_METADATA, meta);

        Entity updated = storage.entities().update(app.id(), collection, entity.uuid().toString(), patch);
        indexing.publishUpsert(app.id(), collection, updated.uuid(), updated.version(), sync);
        return UsergridResponse.of(
                "put",
                app.id().toString(),
                null,
                "/" + collection + "/" + updated.uuid(),
                List.of(updated.toUsergridJson(mapper)),
                null,
                started);
    }

    /**
     * Usergrid's {@code PUT /users/{user}/password} with {@code oldpassword} and {@code newpassword}.
     * App users must give the old password; administrators and clients may omit it.
     */
    @PUT
    @Path("/{idOrName}/password")
    @Consumes(MediaType.APPLICATION_JSON)
    public UsergridResponse changePassword(
            @PathParam("org") String orgName,
            @PathParam("app") String appName,
            @PathParam("collection") String rawCollection,
            @PathParam("idOrName") String idOrName,
            JsonNode body) {
        long started = System.currentTimeMillis();
        Application app = resolveApp(orgName, appName);
        String collection = collectionOf(app, rawCollection);
        if (!"users".equals(collection) || body == null || !body.isObject()) {
            throw new BadRequestException("invalid_request", "Use PUT /users/{user}/password with a JSON object");
        }
        Entity user = requireEntity(app, collection, resolveMe(collection, idOrName));
        String oldPassword = body.hasNonNull("oldpassword") ? body.get("oldpassword").asText() : null;
        String newPassword = body.hasNonNull("newpassword") ? body.get("newpassword").asText() : null;
        if (oldPassword == null && requestAuth.principal().type() == Principal.Type.USER) {
            throw new BadRequestException("invalid_request", "Parameter 'oldpassword' is required");
        }
        auth.changeUserPassword(app.id(), user.uuid(), oldPassword, newPassword);
        return UsergridResponse.of(
                "set user password",
                app.id().toString(),
                null,
                "/" + collection + "/" + user.uuid() + "/password",
                List.of(),
                null,
                started);
    }

    /**
     * Usergrid's {@code PUT /users/{user}/revoketoken?token=...}: revokes one of the user's access
     * tokens (what SDKs call on logout). See {@link #revokeTokens} for all of them.
     */
    @PUT
    @Path("/{idOrName}/revoketoken")
    public UsergridResponse revokeToken(
            @PathParam("org") String orgName,
            @PathParam("app") String appName,
            @PathParam("collection") String rawCollection,
            @PathParam("idOrName") String idOrName,
            @QueryParam("token") String token) {
        long started = System.currentTimeMillis();
        Application app = resolveApp(orgName, appName);
        String collection = collectionOf(app, rawCollection);
        if (!"users".equals(collection)) {
            throw new NotFoundException("not_found", "Resource not found");
        }
        Entity user = requireEntity(app, collection, resolveMe(collection, idOrName));
        auth.revokeUserToken(token, user.uuid());
        return UsergridResponse.of(
                "revoked user token",
                app.id().toString(),
                null,
                "/" + collection + "/" + user.uuid() + "/revoketoken",
                List.of(),
                null,
                started);
    }

    /**
     * Usergrid's {@code PUT /users/{user}/revoketokens}: ends every access and refresh token of the
     * user (what SDKs call {@code logoutAllSessions}). Path RBAC limits callers to the user
     * themself and app or org administrators. The user can log in again afterwards.
     */
    @PUT
    @Path("/{idOrName}/revoketokens")
    public UsergridResponse revokeTokens(
            @PathParam("org") String orgName,
            @PathParam("app") String appName,
            @PathParam("collection") String rawCollection,
            @PathParam("idOrName") String idOrName) {
        long started = System.currentTimeMillis();
        Application app = resolveApp(orgName, appName);
        String collection = collectionOf(app, rawCollection);
        if (!"users".equals(collection)) {
            throw new NotFoundException("not_found", "Resource not found");
        }
        Entity user = requireEntity(app, collection, resolveMe(collection, idOrName));
        auth.invalidateUserSessions(app.id(), user.uuid());
        return UsergridResponse.of(
                "revoked user tokens",
                app.id().toString(),
                null,
                "/" + collection + "/" + user.uuid() + "/revoketokens",
                List.of(),
                null,
                started);
    }

    @DELETE
    @Path("/{idOrName}")
    public UsergridResponse delete(
            @PathParam("org") String orgName,
            @PathParam("app") String appName,
            @PathParam("collection") String rawCollection,
            @PathParam("idOrName") String idOrName,
            @QueryParam("sync") @DefaultValue("false") boolean sync) {
        long started = System.currentTimeMillis();
        Application app = resolveApp(orgName, appName);
        String collection = collectionOf(app, rawCollection);

        if ("roles".equals(collection)) {
            Entity role = requireEntity(app, collection, idOrName);
            if (BuiltInRoles.NAMES.contains(roleName(role))) {
                throw new BadRequestException("builtin_role", "Built-in role '" + roleName(role) + "' cannot be deleted");
            }
        }

        Entity deleted = storage.entities().delete(app.id(), collection, idOrName);
        storage.scheduleEdgeCleanup(app.id(), deleted.uuid());
        switch (collection) {
            case "users" -> {
                storage.auth().deleteUserPassword(app.id(), deleted.uuid());
                auth.invalidateUserSessions(app.id(), deleted.uuid());
                storage.rbac().deleteUser(app.id(), deleted.uuid());
                activities.cleanup(app.id(), deleted.uuid());
            }
            case "groups" -> {
                storage.rbac().deleteGroup(app.id(), deleted.uuid());
                activities.cleanup(app.id(), deleted.uuid());
            }
            case "roles" -> rbacService.deleteRole(app.id(), roleName(deleted));
            default -> {
                // no RBAC data
            }
        }
        if (deleted.properties().has(FILE_METADATA)) {
            assets.delete(app.id(), deleted.uuid());
        }
        indexing.publishDelete(app.id(), collection, deleted.uuid(), deleted.version() + 1L, sync);
        return UsergridResponse.of(
                "delete",
                app.id().toString(),
                null,
                "/" + collection + "/" + deleted.uuid(),
                List.of(deleted.toUsergridJson(mapper)),
                null,
                started);
    }

    // ---- Graph connections and RBAC memberships ----------------------------------------------

    @POST
    @Path("/{idOrName}/{verb}/{targetCollection}/{targetIdOrName}")
    public UsergridResponse connect(
            @PathParam("org") String orgName,
            @PathParam("app") String appName,
            @PathParam("collection") String rawCollection,
            @PathParam("idOrName") String idOrName,
            @PathParam("verb") String rawVerb,
            @PathParam("targetCollection") String rawTargetCollection,
            @PathParam("targetIdOrName") String targetIdOrName) {
        long started = System.currentTimeMillis();
        Application app = resolveApp(orgName, appName);
        String srcCol = collectionOf(app, rawCollection);
        String dstCol = collectionOf(app, rawTargetCollection);
        String verb = CollectionNames.normalizeVerb(rawVerb);

        Optional<Membership> membership = Membership.of(srcCol, verb);
        if (membership.isPresent() && membership.get().targetCollection().equals(dstCol)) {
            return changeMembership(app, membership.get(), idOrName, targetIdOrName, true, started);
        }

        Entity dst = requireEntity(app, dstCol, targetIdOrName);
        return connectEntities(app, srcCol, idOrName, verb, dst, started);
    }

    private UsergridResponse connectEntities(Application app, String srcCol, String idOrName, String verb,
                                             Entity dst, long started) {
        Entity src = requireEntity(app, srcCol, idOrName);
        GraphEdge edge = storage.graph().connect(app.id(), src, verb, dst);
        indexing.publishEdgeMutated(app.id(), src, dst);

        return UsergridResponse.of(
                "post",
                app.id().toString(),
                null,
                "/" + srcCol + "/" + src.uuid() + "/" + edge.edgeType() + "/" + dst.collection() + "/" + dst.uuid(),
                List.of(dst.toUsergridJson(mapper)),
                null,
                started);
    }

    /**
     * Usergrid's short connect form {@code /{collection}/{id}/{verb}/{targetUuid}}: the target is
     * named by UUID alone, so its collection is looked up.
     */
    private Entity requireTargetByUuid(Application app, String srcCol, String rawVerb, String target) {
        UUID id;
        try {
            id = UUID.fromString(target);
        } catch (IllegalArgumentException e) {
            throw new BadRequestException("invalid_request",
                    "Use /" + srcCol + "/{id}/" + rawVerb + "/{targetCollection}/{targetId}, or a target UUID, to connect entities");
        }
        return storage.entities().findAnyById(app.id(), id)
                .orElseThrow(() -> new NotFoundException("entity_not_found", "Entity '" + target + "' not found"));
    }

    /**
     * Usergrid's short form for RBAC memberships, for example {@code POST /groups/admins/users/dave}
     * or {@code POST /users/dave/roles/editor}.
     */
    @POST
    @Path("/{idOrName}/{verb}/{targetIdOrName}")
    public UsergridResponse addMembership(
            @PathParam("org") String orgName,
            @PathParam("app") String appName,
            @PathParam("collection") String rawCollection,
            @PathParam("idOrName") String idOrName,
            @PathParam("verb") String rawVerb,
            @PathParam("targetIdOrName") String targetIdOrName) {
        long started = System.currentTimeMillis();
        Application app = resolveApp(orgName, appName);
        String srcCol = collectionOf(app, rawCollection);
        Optional<Membership> m = Membership.of(srcCol, CollectionNames.normalizeVerb(rawVerb));
        if (m.isPresent()) {
            return changeMembership(app, m.get(), idOrName, targetIdOrName, true, started);
        }
        Entity dst = requireTargetByUuid(app, srcCol, rawVerb, targetIdOrName);
        return connectEntities(app, srcCol, idOrName, CollectionNames.normalizeVerb(rawVerb), dst, started);
    }

    @DELETE
    @Path("/{idOrName}/{verb}/{targetIdOrName}")
    public UsergridResponse removeMembership(
            @PathParam("org") String orgName,
            @PathParam("app") String appName,
            @PathParam("collection") String rawCollection,
            @PathParam("idOrName") String idOrName,
            @PathParam("verb") String rawVerb,
            @PathParam("targetIdOrName") String targetIdOrName) {
        long started = System.currentTimeMillis();
        Application app = resolveApp(orgName, appName);
        String srcCol = collectionOf(app, rawCollection);
        Optional<Membership> m = Membership.of(srcCol, CollectionNames.normalizeVerb(rawVerb));
        if (m.isPresent()) {
            return changeMembership(app, m.get(), idOrName, targetIdOrName, false, started);
        }
        Entity dst = requireTargetByUuid(app, srcCol, rawVerb, targetIdOrName);
        return disconnectEntities(app, srcCol, idOrName, CollectionNames.normalizeVerb(rawVerb), dst, started);
    }

    @DELETE
    @Path("/{idOrName}/{verb}/{targetCollection}/{targetIdOrName}")
    public UsergridResponse disconnect(
            @PathParam("org") String orgName,
            @PathParam("app") String appName,
            @PathParam("collection") String rawCollection,
            @PathParam("idOrName") String idOrName,
            @PathParam("verb") String rawVerb,
            @PathParam("targetCollection") String rawTargetCollection,
            @PathParam("targetIdOrName") String targetIdOrName) {
        long started = System.currentTimeMillis();
        Application app = resolveApp(orgName, appName);
        String srcCol = collectionOf(app, rawCollection);
        String dstCol = collectionOf(app, rawTargetCollection);
        String verb = CollectionNames.normalizeVerb(rawVerb);

        Optional<Membership> membership = Membership.of(srcCol, verb);
        if (membership.isPresent() && membership.get().targetCollection().equals(dstCol)) {
            return changeMembership(app, membership.get(), idOrName, targetIdOrName, false, started);
        }

        Entity dst = requireEntity(app, dstCol, targetIdOrName);
        return disconnectEntities(app, srcCol, idOrName, verb, dst, started);
    }

    private UsergridResponse disconnectEntities(Application app, String srcCol, String idOrName, String verb,
                                                Entity dst, long started) {
        Entity src = requireEntity(app, srcCol, idOrName);
        boolean removed = storage.graph().disconnect(app.id(), src, verb, dst);
        if (removed) {
            indexing.publishEdgeMutated(app.id(), src, dst);
        }

        return UsergridResponse.of(
                "delete",
                app.id().toString(),
                null,
                "/" + srcCol + "/" + src.uuid() + "/" + verb + "/" + dst.collection() + "/" + dst.uuid(),
                removed ? List.of(dst.toUsergridJson(mapper)) : List.of(),
                null,
                started);
    }

    /** Usergrid SDKs list outgoing connections at {@code /{id}/connections/{verb}}. */
    @GET
    @Path("/{idOrName}/connections/{verb}")
    public UsergridResponse listConnections(
            @PathParam("org") String orgName,
            @PathParam("app") String appName,
            @PathParam("collection") String rawCollection,
            @PathParam("idOrName") String idOrName,
            @PathParam("verb") String rawVerb,
            @QueryParam("ql") String ql,
            @QueryParam("limit") @DefaultValue("10") int limit,
            @QueryParam("cursor") String cursor,
            @Context UriInfo uriInfo) {
        return listOutgoing(orgName, appName, rawCollection, idOrName, rawVerb, ql, limit, cursor, uriInfo);
    }

    @GET
    @Path("/{idOrName}/{verb}")
    public UsergridResponse listOutgoing(
            @PathParam("org") String orgName,
            @PathParam("app") String appName,
            @PathParam("collection") String rawCollection,
            @PathParam("idOrName") String idOrName,
            @PathParam("verb") String rawVerb,
            @QueryParam("ql") String ql,
            @QueryParam("limit") @DefaultValue("10") int limit,
            @QueryParam("cursor") String cursor,
            @Context UriInfo uriInfo) {
        long started = System.currentTimeMillis();
        Application app = resolveApp(orgName, appName);
        String srcCol = collectionOf(app, rawCollection);
        String verb = CollectionNames.normalizeVerb(rawVerb);

        if ("permissions".equals(verb) && isPermissionHolder(srcCol)) {
            Entity holder = requireEntity(app, srcCol, idOrName);
            return permissionsResponse("get", app, srcCol, holder, started);
        }
        Optional<Membership> membership = Membership.of(srcCol, verb);
        if (membership.isPresent()) {
            Entity src = requireEntity(app, srcCol, idOrName);
            return membershipList(app, membership.get(), src, started);
        }
        if (ActivityService.isSource(srcCol)
                && (ActivityService.ACTIVITIES.equals(verb) || ActivityService.FEED.equals(verb))) {
            return listActivities(app, requireEntity(app, srcCol, idOrName), verb, ql, limit, cursor, uriInfo, started);
        }

        Entity src = requireEntity(app, srcCol, idOrName);
        Page<ObjectNode> page = executeQlOrCql(
                ql,
                QueryScope.outgoingEdges(app.id(), src.uuid(), verb),
                limit,
                cursor,
                () -> storage.graph().listOutgoing(app.id(), src.uuid(), verb, limit, cursor));

        decorateConnected(page.items(), "/" + srcCol + "/" + src.uuid() + "/" + verb, verb, false);
        return UsergridResponse.of(
                "get",
                app.id().toString(),
                publicParams(uriInfo),
                "/" + srcCol + "/" + src.uuid() + "/" + verb,
                page.items(),
                page.cursor(),
                started);
    }

    /**
     * Posts a Usergrid activity for a user or group. The activity is stored in the
     * {@code activities} collection and linked to the poster; feeds of followers or group members
     * are filled in asynchronously.
     */
    @POST
    @Path("/{idOrName}/activities")
    @Consumes(MediaType.APPLICATION_JSON)
    public UsergridResponse postActivity(
            @PathParam("org") String orgName,
            @PathParam("app") String appName,
            @PathParam("collection") String rawCollection,
            @PathParam("idOrName") String idOrName,
            @QueryParam("sync") @DefaultValue("false") boolean sync,
            JsonNode body) {
        long started = System.currentTimeMillis();
        Application app = resolveApp(orgName, appName);
        String collection = collectionOf(app, rawCollection);
        if (!ActivityService.isSource(collection)) {
            throw new BadRequestException("invalid_request", "Activities can be posted only to /users and /groups");
        }
        Entity source = requireEntity(app, collection, idOrName);
        Entity activity = activities.post(app.id(), source, body, sync);
        return UsergridResponse.of(
                "post",
                app.id().toString(),
                null,
                "/" + collection + "/" + source.uuid() + "/activities",
                List.of(activity.toUsergridJson(mapper)),
                null,
                started);
    }

    private UsergridResponse listActivities(Application app, Entity source, String verb, String ql,
                                            int limit, String cursor, UriInfo uriInfo, long started) {
        boolean feed = ActivityService.FEED.equals(verb);
        Page<ObjectNode> page;
        if (!feed && ql != null && !ql.isBlank()) {
            page = qlQueryService.execute(ql, QueryScope.outgoingEdges(app.id(), source.uuid(), verb), limit, cursor);
        } else {
            Page<Entity> found = feed
                    ? activities.feed(app.id(), source, limit, cursor)
                    : activities.activities(app.id(), source, limit, cursor);
            page = new Page<>(found.items().stream().map(e -> e.toUsergridJson(mapper)).toList(), found.cursor());
        }
        return UsergridResponse.of(
                "get",
                app.id().toString(),
                publicParams(uriInfo),
                "/" + source.collection() + "/" + source.uuid() + "/" + verb,
                page.items(),
                page.cursor(),
                started);
    }

    @GET
    @Path("/{idOrName}/connecting/{verb}")
    public UsergridResponse listIncoming(
            @PathParam("org") String orgName,
            @PathParam("app") String appName,
            @PathParam("collection") String rawCollection,
            @PathParam("idOrName") String idOrName,
            @PathParam("verb") String rawVerb,
            @QueryParam("ql") String ql,
            @QueryParam("limit") @DefaultValue("10") int limit,
            @QueryParam("cursor") String cursor,
            @Context UriInfo uriInfo) {
        long started = System.currentTimeMillis();
        Application app = resolveApp(orgName, appName);
        String dstCol = collectionOf(app, rawCollection);
        String verb = CollectionNames.normalizeVerb(rawVerb);

        Entity dst = requireEntity(app, dstCol, idOrName);
        Page<ObjectNode> page = executeQlOrCql(
                ql,
                QueryScope.incomingEdges(app.id(), dst.uuid(), verb),
                limit,
                cursor,
                () -> storage.graph().listIncoming(app.id(), dst.uuid(), verb, limit, cursor));

        decorateConnected(page.items(), "/" + dstCol + "/" + dst.uuid() + "/connecting", verb, true);
        return UsergridResponse.of(
                "get",
                app.id().toString(),
                publicParams(uriInfo),
                "/" + dstCol + "/" + dst.uuid() + "/connecting/" + verb,
                page.items(),
                page.cursor(),
                started);
    }

    // ---- Permissions -------------------------------------------------------------------------

    /**
     * Grants permissions to a role ({@code /roles/{role}/permissions}) or directly to a user
     * ({@code /users/{user}/permissions}). Body: {@code {"permission": "get,put:/posts/*"}} or
     * {@code {"permissions": [...]}}.
     */
    @POST
    @Path("/{idOrName}/permissions")
    @Consumes(MediaType.APPLICATION_JSON)
    public UsergridResponse grantPermission(
            @PathParam("org") String orgName,
            @PathParam("app") String appName,
            @PathParam("collection") String rawCollection,
            @PathParam("idOrName") String idOrName,
            JsonNode body) {
        long started = System.currentTimeMillis();
        Application app = resolveApp(orgName, appName);
        String collection = requirePermissionHolder(app, rawCollection);
        Entity holder = requireEntity(app, collection, idOrName);
        for (String perm : permissionsFrom(body)) {
            if ("roles".equals(collection)) {
                rbacService.grantRolePermission(app.id(), roleName(holder), perm);
            } else {
                rbacService.grantUserPermission(app.id(), holder.uuid(), perm);
            }
        }
        return permissionsResponse("post", app, collection, holder, started);
    }

    @DELETE
    @Path("/{idOrName}/permissions")
    public UsergridResponse revokePermission(
            @PathParam("org") String orgName,
            @PathParam("app") String appName,
            @PathParam("collection") String rawCollection,
            @PathParam("idOrName") String idOrName,
            @QueryParam("permission") String permission) {
        long started = System.currentTimeMillis();
        Application app = resolveApp(orgName, appName);
        String collection = requirePermissionHolder(app, rawCollection);
        Entity holder = requireEntity(app, collection, idOrName);
        if (permission == null || permission.isBlank()) {
            throw new BadRequestException("invalid_request", "Query parameter 'permission' is required");
        }
        if ("roles".equals(collection)) {
            rbacService.revokeRolePermission(app.id(), roleName(holder), permission);
        } else {
            rbacService.revokeUserPermission(app.id(), holder.uuid(), permission);
        }
        return permissionsResponse("delete", app, collection, holder, started);
    }

    // ---- Helpers -----------------------------------------------------------------------------

    /** An RBAC relation addressed as {@code /{collection}/{id}/{verb}/{target}}. */
    record Membership(String collection, String verb, String targetCollection) {

        private static final List<Membership> ALL = List.of(
                new Membership("users", "roles", "roles"),
                new Membership("roles", "users", "users"),
                new Membership("groups", "roles", "roles"),
                new Membership("roles", "groups", "groups"),
                new Membership("groups", "users", "users"),
                new Membership("users", "groups", "groups"));

        static Optional<Membership> of(String collection, String verb) {
            return ALL.stream()
                    .filter(m -> m.collection().equals(collection) && m.verb().equals(verb))
                    .findFirst();
        }
    }

    private UsergridResponse changeMembership(Application app, Membership m, String srcId, String dstId,
                                              boolean add, long started) {
        Entity src = requireEntity(app, m.collection(), srcId);
        Entity dst = requireEntity(app, m.targetCollection(), dstId);
        Entity user = pick("users", src, dst);
        Entity group = pick("groups", src, dst);
        Entity role = pick("roles", src, dst);
        RbacRepository rbac = storage.rbac();
        UUID appId = app.id();
        if (user != null && role != null) {
            if (add) {
                rbac.assignUserRole(appId, user.uuid(), roleName(role));
            } else {
                rbac.removeUserRole(appId, user.uuid(), roleName(role));
            }
        } else if (group != null && role != null) {
            if (add) {
                rbac.assignGroupRole(appId, group.uuid(), roleName(role));
            } else {
                rbac.removeGroupRole(appId, group.uuid(), roleName(role));
            }
        } else {
            if (add) {
                rbac.addGroupUser(appId, group.uuid(), user.uuid());
            } else {
                rbac.removeGroupUser(appId, group.uuid(), user.uuid());
            }
        }
        return UsergridResponse.of(
                add ? "post" : "delete",
                appId.toString(),
                null,
                "/" + m.collection() + "/" + src.uuid() + "/" + m.verb() + "/" + dst.uuid(),
                List.of(dst.toUsergridJson(mapper)),
                null,
                started);
    }

    private UsergridResponse membershipList(Application app, Membership m, Entity src, long started) {
        RbacRepository rbac = storage.rbac();
        UUID appId = app.id();
        List<Entity> related = new ArrayList<>();
        switch (m.collection() + "/" + m.verb()) {
            case "users/roles" -> rbac.listUserRoles(appId, src.uuid())
                    .forEach(r -> storage.entities().findByIdOrName(appId, "roles", r).ifPresent(related::add));
            case "groups/roles" -> rbac.listGroupRoles(appId, src.uuid())
                    .forEach(r -> storage.entities().findByIdOrName(appId, "roles", r).ifPresent(related::add));
            case "roles/users" -> rbac.listRoleUsers(appId, roleName(src))
                    .forEach(id -> storage.entities().findById(appId, "users", id).ifPresent(related::add));
            case "roles/groups" -> rbac.listRoleGroups(appId, roleName(src))
                    .forEach(id -> storage.entities().findById(appId, "groups", id).ifPresent(related::add));
            case "groups/users" -> rbac.listGroupUsers(appId, src.uuid())
                    .forEach(id -> storage.entities().findById(appId, "users", id).ifPresent(related::add));
            case "users/groups" -> rbac.listUserGroups(appId, src.uuid())
                    .forEach(id -> storage.entities().findById(appId, "groups", id).ifPresent(related::add));
            default -> throw new IllegalStateException("Unknown membership " + m);
        }
        return UsergridResponse.of(
                "get",
                appId.toString(),
                null,
                "/" + m.collection() + "/" + src.uuid() + "/" + m.verb(),
                related.stream().map(e -> e.toUsergridJson(mapper)).toList(),
                null,
                started);
    }

    private UsergridResponse permissionsResponse(String action, Application app, String collection,
                                                 Entity holder, long started) {
        List<String> perms = "roles".equals(collection)
                ? storage.rbac().listRolePermissions(app.id(), roleName(holder))
                : storage.rbac().listUserPermissions(app.id(), holder.uuid());
        return UsergridResponse.of(
                action,
                app.id().toString(),
                null,
                "/" + collection + "/" + holder.uuid() + "/permissions",
                List.of(),
                null,
                started).withData(perms);
    }

    private static boolean isPermissionHolder(String collection) {
        return "roles".equals(collection) || "users".equals(collection);
    }

    private String requirePermissionHolder(Application app, String rawCollection) {
        String collection = collectionOf(app, rawCollection);
        if (!isPermissionHolder(collection)) {
            throw new BadRequestException("invalid_request", "Permissions can be set only on /roles and /users");
        }
        return collection;
    }

    private static List<String> permissionsFrom(JsonNode body) {
        List<String> out = new ArrayList<>();
        if (body != null && body.hasNonNull("permission")) {
            out.add(body.get("permission").asText());
        }
        if (body != null && body.has("permissions") && body.get("permissions").isArray()) {
            body.get("permissions").forEach(p -> out.add(p.asText()));
        }
        if (out.isEmpty()) {
            throw new BadRequestException("invalid_request", "Body must contain 'permission' or 'permissions'");
        }
        return out;
    }

    private static Entity pick(String collection, Entity a, Entity b) {
        if (collection.equals(a.collection())) {
            return a;
        }
        return collection.equals(b.collection()) ? b : null;
    }

    private static String roleName(Entity role) {
        if (role.uniqueName() != null) {
            return role.uniqueName();
        }
        JsonNode name = role.properties().get("name");
        if (name == null || !name.isValueNode()) {
            throw new BadRequestException("invalid_role", "Role " + role.uuid() + " has no name");
        }
        return RbacRepository.roleName(name.asText());
    }

    /** Removes {@code password} from a {@code /users} payload and returns it. */
    private static String takePassword(String collection, ObjectNode input) {
        if (!"users".equals(collection) || !input.has("password")) {
            return null;
        }
        JsonNode pw = input.remove("password");
        if (pw == null || pw.isNull()) {
            return null;
        }
        if (!pw.isTextual()) {
            throw new BadRequestException("invalid_password", "password must be a string");
        }
        return pw.asText();
    }

    private Response downloadAsset(Application app, Entity entity) {
        JsonNode meta = entity.properties().get(FILE_METADATA);
        if (meta == null || !meta.isObject()) {
            throw new NotFoundException("asset_not_found", "Entity " + entity.uuid() + " has no binary asset");
        }
        ResponseInputStream<GetObjectResponse> in = assets.get(app.id(), entity.uuid());
        String type = meta.path("content-type").asText(MediaType.APPLICATION_OCTET_STREAM);
        StreamingOutput stream = out -> {
            try (in) {
                in.transferTo(out);
            }
        };
        Response.ResponseBuilder rb = Response.ok(stream).type(type);
        if (meta.hasNonNull("etag")) {
            rb.header(HttpHeaders.ETAG, "\"" + meta.get("etag").asText() + "\"");
        }
        return rb.build();
    }

    /** True unless the Accept header names JSON or a wildcard that covers it. */
    static boolean wantsBinary(String accept) {
        if (accept == null || accept.isBlank()) {
            return false;
        }
        for (String part : accept.split(",")) {
            String type = part.split(";", 2)[0].trim().toLowerCase(java.util.Locale.ROOT);
            if (type.isEmpty() || type.equals("*/*") || type.equals("application/*")
                    || type.equals("application/json") || type.endsWith("+json")) {
                return false;
            }
        }
        return true;
    }

    private static long parseLength(String header) {
        if (header == null || header.isBlank()) {
            return -1L;
        }
        try {
            return Long.parseLong(header.trim());
        } catch (NumberFormatException e) {
            throw new BadRequestException("invalid_request", "Invalid Content-Length");
        }
    }

    /** Query parameters echoed in responses, without the access token. */
    private static java.util.Map<String, List<String>> publicParams(UriInfo uriInfo) {
        var params = new java.util.LinkedHashMap<>(uriInfo.getQueryParameters());
        params.remove("access_token");
        return params;
    }

    private Page<ObjectNode> executeQlOrCql(
            String ql,
            QueryScope scope,
            int limit,
            String cursor,
            Supplier<Page<Entity>> cqlSupplier) {
        if (ql != null && !ql.isBlank()) {
            return qlQueryService.execute(ql, scope, limit, cursor);
        }
        Page<Entity> page = cqlSupplier.get();
        List<ObjectNode> items = page.items().stream()
                .map(e -> e.toUsergridJson(mapper))
                .toList();
        return new Page<>(items, page.cursor());
    }

    private Entity requireEntity(Application app, String collection, String idOrName) {
        return storage.entities().findByIdOrName(app.id(), collection, idOrName)
                .orElseThrow(() -> new NotFoundException("entity_not_found",
                        "Entity '" + idOrName + "' not found in collection '" + collection + "'"));
    }

    /** Collection named by a path segment: the singular type names SDKs use are mapped to the collection. */
    private String collectionOf(Application app, String rawCollection) {
        return storage.entities().resolveCollection(app.id(), rawCollection);
    }

    private Application resolveApp(String orgName, String appName) {
        return storage.tenants().findApplication(orgName, appName)
                .orElseThrow(() -> new NotFoundException("application_not_found",
                        "Application '" + orgName + "/" + appName + "' not found"));
    }

    private static List<ObjectNode> extractInputs(JsonNode body) {
        if (body == null) {
            throw new BadRequestException("invalid_request", "Request body is required");
        }
        if (body instanceof ObjectNode obj) {
            return List.of(obj);
        }
        if (body instanceof ArrayNode arr) {
            if (arr.isEmpty()) {
                throw new BadRequestException("invalid_request", "Batch array must not be empty");
            }
            List<ObjectNode> items = new ArrayList<>(arr.size());
            for (JsonNode item : arr) {
                if (!(item instanceof ObjectNode obj)) {
                    throw new BadRequestException("invalid_request",
                            "Every element in a batch array must be a JSON object");
                }
                items.add(obj);
            }
            return items;
        }
        throw new BadRequestException("invalid_request",
                "Request body must be a JSON object or an array of JSON objects");
    }
}
