package org.losergrid.api.auth;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.losergrid.api.config.AuthConfig;
import org.losergrid.api.config.CqlStorage;
import org.losergrid.api.config.IndexingPipeline;
import org.losergrid.core.auth.BuiltInRoles;
import org.losergrid.core.auth.Permission;
import org.losergrid.core.auth.PermissionSet;
import org.losergrid.core.exception.ConflictException;
import org.losergrid.core.model.Application;
import org.losergrid.core.model.Entity;
import org.losergrid.storage.cql.RbacRepository;

/**
 * Resolves a caller's effective permissions and manages roles, grants and memberships.
 *
 * <p>Effective permissions of an app user are the union of: the {@code guest} role, the
 * {@code default} role, roles assigned to the user, roles of the user's groups, and the user's
 * own grants. An anonymous caller gets only the {@code guest} role.
 */
@ApplicationScoped
public class RbacService {

    private final CqlStorage storage;
    private final IndexingPipeline indexing;
    private final AuthConfig config;
    private final ObjectMapper mapper;

    private final Set<UUID> seededApps = ConcurrentHashMap.newKeySet();
    private final Map<String, CachedPerms> rolePermCache = new ConcurrentHashMap<>();

    private record CachedPerms(List<String> permissions, long loadedAtNanos) {
    }

    @Inject
    public RbacService(CqlStorage storage, IndexingPipeline indexing, AuthConfig config, ObjectMapper mapper) {
        this.storage = storage;
        this.indexing = indexing;
        this.config = config;
        this.mapper = mapper;
    }

    private RbacRepository rbac() {
        return storage.rbac();
    }

    /**
     * Creates the {@code admin}, {@code default} and {@code guest} role entities and their
     * permissions the first time an application is used with auth enabled.
     */
    public void ensureBuiltInRoles(Application app) {
        if (seededApps.contains(app.id())) {
            return;
        }
        if (!rbac().isSeeded(app.id())) {
            for (String role : List.of(BuiltInRoles.ADMIN, BuiltInRoles.DEFAULT, BuiltInRoles.GUEST)) {
                ObjectNode props = mapper.createObjectNode();
                props.put("name", role);
                props.put("title", Character.toUpperCase(role.charAt(0)) + role.substring(1));
                try {
                    Entity entity = storage.entities().create(app.id(), "roles", props);
                    indexing.publishUpsert(app.id(), "roles", entity.uuid(), entity.version(), false);
                } catch (ConflictException alreadyExists) {
                    // Another node, or an earlier partial run, created it.
                }
                for (String perm : BuiltInRoles.PERMISSIONS.get(role)) {
                    rbac().grantRolePermission(app.id(), role, perm);
                }
            }
            rbac().markSeeded(app.id());
            invalidate(app.id());
        }
        seededApps.add(app.id());
    }

    /** Returns the permissions that apply to {@code principal} inside {@code appId}. */
    public PermissionSet effectivePermissions(UUID appId, Principal principal) {
        Set<String> perms = new LinkedHashSet<>(rolePermissions(appId, BuiltInRoles.GUEST));
        if (principal.type() == Principal.Type.USER) {
            UUID userId = principal.userId();
            for (String role : rolesOf(appId, userId)) {
                perms.addAll(rolePermissions(appId, role));
            }
            perms.addAll(rbac().listUserPermissions(appId, userId));
        }
        return PermissionSet.of(perms);
    }

    /** All roles of a user: {@code default}, direct roles, and roles of the user's groups. */
    public Set<String> rolesOf(UUID appId, UUID userId) {
        Set<String> roles = new LinkedHashSet<>();
        roles.add(BuiltInRoles.DEFAULT);
        roles.addAll(rbac().listUserRoles(appId, userId));
        for (UUID groupId : rbac().listUserGroups(appId, userId)) {
            roles.addAll(rbac().listGroupRoles(appId, groupId));
        }
        return roles;
    }

    /** Values for permission path variables, such as {@code ${user}}. */
    public static Map<String, List<String>> variablesFor(Principal principal) {
        if (principal.type() != Principal.Type.USER) {
            return Map.of();
        }
        List<String> user = new ArrayList<>();
        user.add(principal.subjectId());
        if (principal.username() != null) {
            user.add(principal.username());
        }
        return Map.of("user", user);
    }

    public List<String> rolePermissions(UUID appId, String role) {
        long ttl = config.permissionCacheTtl().toNanos();
        String key = appId + "|" + RbacRepository.roleName(role);
        if (ttl > 0) {
            CachedPerms cached = rolePermCache.get(key);
            if (cached != null && System.nanoTime() - cached.loadedAtNanos() < ttl) {
                return cached.permissions();
            }
        }
        List<String> loaded = rbac().listRolePermissions(appId, role);
        if (ttl > 0) {
            rolePermCache.put(key, new CachedPerms(loaded, System.nanoTime()));
        }
        return loaded;
    }

    // ---- Mutations (each invalidates the local cache for the app) ----------------------------

    public String grantRolePermission(UUID appId, String role, String raw) {
        String perm = Permission.parse(raw).text();
        rbac().grantRolePermission(appId, role, perm);
        invalidate(appId);
        return perm;
    }

    public String revokeRolePermission(UUID appId, String role, String raw) {
        String perm = Permission.parse(raw).text();
        rbac().revokeRolePermission(appId, role, perm);
        invalidate(appId);
        return perm;
    }

    public String grantUserPermission(UUID appId, UUID userId, String raw) {
        String perm = Permission.parse(raw).text();
        rbac().grantUserPermission(appId, userId, perm);
        return perm;
    }

    public String revokeUserPermission(UUID appId, UUID userId, String raw) {
        String perm = Permission.parse(raw).text();
        rbac().revokeUserPermission(appId, userId, perm);
        return perm;
    }

    public void deleteRole(UUID appId, String role) {
        rbac().deleteRole(appId, role);
        invalidate(appId);
    }

    private void invalidate(UUID appId) {
        String prefix = appId + "|";
        rolePermCache.keySet().removeIf(k -> k.startsWith(prefix));
    }
}
