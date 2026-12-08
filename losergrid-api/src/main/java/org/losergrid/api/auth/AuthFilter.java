package org.losergrid.api.auth;

import jakarta.inject.Inject;
import jakarta.ws.rs.HttpMethod;
import jakarta.ws.rs.container.ContainerRequestContext;
import jakarta.ws.rs.container.ResourceInfo;
import jakarta.ws.rs.core.HttpHeaders;
import jakarta.ws.rs.core.PathSegment;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import org.jboss.resteasy.reactive.server.ServerRequestFilter;
import org.losergrid.api.config.AuthConfig;
import org.losergrid.api.config.CqlStorage;
import org.losergrid.core.auth.BuiltInRoles;
import org.losergrid.core.auth.PermissionSet;
import org.losergrid.core.exception.BadRequestException;
import org.losergrid.core.exception.ForbiddenException;
import org.losergrid.core.exception.NotFoundException;
import org.losergrid.core.exception.UnauthorizedException;
import org.losergrid.core.model.Application;

/**
 * Authenticates bearer tokens and enforces {@link Access} levels and path-based RBAC.
 *
 * <p>This is a post-matching filter, so it knows the target resource method. For blocking
 * and {@code @RunOnVirtualThread} endpoints Quarkus REST runs it on the same thread as the
 * endpoint, so its CQL lookups do not block the event loop.
 */
public class AuthFilter {

    private static final Set<String> MEMBERSHIP_COLLECTIONS = Set.of("users", "groups");
    private static final Set<String> RBAC_SUBRESOURCES = Set.of("roles", "permissions", "groups", "users");

    private final AuthConfig config;
    private final AuthService auth;
    private final RbacService rbac;
    private final RequestAuth requestAuth;
    private final CqlStorage storage;

    @Inject
    public AuthFilter(AuthConfig config, AuthService auth, RbacService rbac, RequestAuth requestAuth,
                      CqlStorage storage) {
        this.config = config;
        this.auth = auth;
        this.rbac = rbac;
        this.requestAuth = requestAuth;
        this.storage = storage;
    }

    @ServerRequestFilter
    public void filter(ContainerRequestContext ctx, ResourceInfo resourceInfo) {
        if (!config.enabled()) {
            return;
        }
        Access.Level level = levelOf(resourceInfo);
        if (level == Access.Level.PUBLIC) {
            return;
        }

        Principal principal = authenticate(ctx);
        requestAuth.set(principal);

        switch (level) {
            case SYSADMIN -> require(principal, principal.sysadmin());
            case ADMIN -> require(principal, principal.type() == Principal.Type.ADMIN);
            case ORG_CREATE -> require(principal,
                    config.openRegistration() || principal.type() == Principal.Type.ADMIN);
            case ORG_ADMIN -> require(principal, hasOrgAccess(principal, orgFromPath(ctx)));
            case APP_DATA -> authorizeAppData(ctx, principal);
            default -> throw new IllegalStateException("Unhandled access level " + level);
        }
    }

    private Principal authenticate(ContainerRequestContext ctx) {
        String header = ctx.getHeaderString(HttpHeaders.AUTHORIZATION);
        String token = null;
        if (header != null && header.regionMatches(true, 0, "Bearer ", 0, 7)) {
            token = header.substring(7).trim();
        } else if (header == null) {
            // Usergrid clients may pass ?access_token=...
            token = ctx.getUriInfo().getQueryParameters().getFirst("access_token");
        }
        if (token == null || token.isBlank()) {
            return Principal.ANONYMOUS;
        }
        return auth.authenticate(token);
    }

    private void authorizeAppData(ContainerRequestContext ctx, Principal principal) {
        List<PathSegment> segments = ctx.getUriInfo().getPathSegments();
        if (segments.size() < 2) {
            throw new NotFoundException("not_found", "Resource not found");
        }
        String orgName = segments.get(0).getPath();
        String appName = segments.get(1).getPath();
        Application app = storage.tenants().findApplication(orgName, appName)
                .orElseThrow(() -> new NotFoundException("application_not_found",
                        "Application '" + orgName + "/" + appName + "' not found"));
        rbac.ensureBuiltInRoles(app);

        // Admins of the org, its clients and the app's own clients have full access.
        if (hasOrgAccess(principal, app.orgName())) {
            return;
        }
        if (principal.type() == Principal.Type.CLIENT) {
            require(principal, app.id().equals(principal.appId()));
            return;
        }
        if (principal.type() == Principal.Type.ADMIN) {
            throw new ForbiddenException("forbidden", "Admin is not a member of organization '" + app.orgName() + "'");
        }
        if (principal.type() == Principal.Type.USER && !app.id().equals(principal.appId())) {
            throw new UnauthorizedException("invalid_token", "Access token is not valid for this application");
        }

        List<String> rel = relativeSegments(segments);
        if (!rel.isEmpty()) {
            // SDKs address entities by their singular type ("/dish/{id}"); permissions name the collection.
            try {
                rel.set(0, storage.entities().resolveCollection(app.id(), rel.get(0)));
            } catch (BadRequestException ignored) {
                // Not a collection name: matched as is, and the resource method rejects it.
            }
        }
        String path = "/" + String.join("/", rel);
        String method = ctx.getMethod();
        PermissionSet perms = rbac.effectivePermissions(app.id(), principal);
        boolean allowed = perms.allows(method, path, RbacService.variablesFor(principal));
        require(principal, allowed);

        if (isRbacMutation(method, rel)) {
            UUID userId = principal.userId();
            boolean appAdmin = userId != null && rbac.rolesOf(app.id(), userId).contains(BuiltInRoles.ADMIN);
            if (!appAdmin) {
                throw new ForbiddenException("forbidden",
                        "Changing roles, permissions or group membership requires the admin role");
            }
        }
    }

    /**
     * Writes that change who can do what: anything under {@code /roles}, and the roles,
     * permissions and membership sub-resources of users and groups.
     */
    static boolean isRbacMutation(String method, List<String> rel) {
        if (HttpMethod.GET.equals(method) || HttpMethod.HEAD.equals(method) || HttpMethod.OPTIONS.equals(method)) {
            return false;
        }
        if (rel.isEmpty()) {
            return false;
        }
        if ("roles".equals(rel.get(0))) {
            return true;
        }
        return rel.size() >= 3
                && MEMBERSHIP_COLLECTIONS.contains(rel.get(0))
                && RBAC_SUBRESOURCES.contains(rel.get(2));
    }

    /** Decoded, lowercased segments after {@code /{org}/{app}}. Rejects traversal tricks. */
    static List<String> relativeSegments(List<PathSegment> segments) {
        List<String> rel = new ArrayList<>();
        for (int i = 2; i < segments.size(); i++) {
            String s = segments.get(i).getPath();
            if (s.isEmpty()) {
                continue;
            }
            if (".".equals(s) || "..".equals(s) || s.contains("/") || s.contains("\\")) {
                throw new BadRequestException("invalid_path", "Path segment '" + s + "' is not allowed");
            }
            rel.add(s.toLowerCase(Locale.ROOT));
        }
        return rel;
    }

    private boolean hasOrgAccess(Principal p, String orgName) {
        if (p.sysadmin()) {
            return true;
        }
        if (orgName == null) {
            return false;
        }
        String org = orgName.toLowerCase(Locale.ROOT);
        return switch (p.type()) {
            case ADMIN -> storage.auth().isOrgAdmin(org, p.username());
            case CLIENT -> p.appId() == null && org.equals(p.orgName());
            default -> false;
        };
    }

    private String orgFromPath(ContainerRequestContext ctx) {
        var params = ctx.getUriInfo().getPathParameters();
        String org = params.getFirst("org");
        if (org != null) {
            return org;
        }
        String appId = params.getFirst("id");
        if (appId != null) {
            try {
                return storage.tenants().findApplicationById(UUID.fromString(appId))
                        .map(Application::orgName)
                        .orElse(null);
            } catch (IllegalArgumentException e) {
                return null;
            }
        }
        return null;
    }

    /** Anonymous callers get 401 so they know to log in; authenticated callers get 403. */
    private static void require(Principal principal, boolean allowed) {
        if (allowed) {
            return;
        }
        if (principal.isAnonymous()) {
            throw new UnauthorizedException("unauthorized", "Authentication is required");
        }
        throw new ForbiddenException("forbidden", "Access denied");
    }

    private static Access.Level levelOf(ResourceInfo info) {
        Method method = info.getResourceMethod();
        if (method != null && method.isAnnotationPresent(Access.class)) {
            return method.getAnnotation(Access.class).value();
        }
        Class<?> type = info.getResourceClass();
        if (type != null && type.isAnnotationPresent(Access.class)) {
            return type.getAnnotation(Access.class).value();
        }
        return Access.Level.SYSADMIN;
    }
}
