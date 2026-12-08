package org.losergrid.storage.cql;

import com.datastax.oss.driver.api.core.CqlIdentifier;
import com.datastax.oss.driver.api.core.CqlSession;
import com.datastax.oss.driver.api.core.cql.BatchStatement;
import com.datastax.oss.driver.api.core.cql.DefaultBatchType;
import com.datastax.oss.driver.api.core.cql.PreparedStatement;
import com.datastax.oss.driver.api.core.cql.Row;
import com.datastax.oss.driver.api.core.cql.SimpleStatement;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;

/**
 * Pure CQL repository for path-based RBAC: role and user permissions, role assignment to users
 * and groups, and group membership. Each relation is written to two tables in a logged batch,
 * so it can be read from either side.
 */
public final class RbacRepository {

    private final CqlSession session;
    private final CqlIdentifier ks;

    private final PreparedStatement markSeeded;
    private final PreparedStatement selectSeeded;

    private final PreparedStatement insertRolePerm;
    private final PreparedStatement deleteRolePerm;
    private final PreparedStatement deleteRolePerms;
    private final PreparedStatement selectRolePerms;

    private final PreparedStatement insertUserPerm;
    private final PreparedStatement deleteUserPerm;
    private final PreparedStatement deleteUserPerms;
    private final PreparedStatement selectUserPerms;

    private final Relation userRoles;
    private final Relation groupRoles;
    private final Relation groupUsers;

    /** A many-to-many relation stored as a forward and a reverse table. */
    private record Relation(
            PreparedStatement insertFwd, PreparedStatement insertRev,
            PreparedStatement deleteFwd, PreparedStatement deleteRev,
            PreparedStatement selectFwd, PreparedStatement selectRev) {
    }

    public RbacRepository(CqlSession session, String keyspace) {
        this.session = Objects.requireNonNull(session, "session");
        this.ks = CqlIdentifier.fromInternal(Objects.requireNonNull(keyspace, "keyspace"));

        markSeeded = prep("INSERT INTO app_rbac (app_id, seeded_at) VALUES (?, ?) IF NOT EXISTS");
        selectSeeded = prep("SELECT app_id FROM app_rbac WHERE app_id = ?");

        insertRolePerm = prep("INSERT INTO role_permissions (app_id, role_name, permission) VALUES (?, ?, ?)");
        deleteRolePerm = prep("DELETE FROM role_permissions WHERE app_id = ? AND role_name = ? AND permission = ?");
        deleteRolePerms = prep("DELETE FROM role_permissions WHERE app_id = ? AND role_name = ?");
        selectRolePerms = prep("SELECT permission FROM role_permissions WHERE app_id = ? AND role_name = ?");

        insertUserPerm = prep("INSERT INTO user_permissions (app_id, user_id, permission) VALUES (?, ?, ?)");
        deleteUserPerm = prep("DELETE FROM user_permissions WHERE app_id = ? AND user_id = ? AND permission = ?");
        deleteUserPerms = prep("DELETE FROM user_permissions WHERE app_id = ? AND user_id = ?");
        selectUserPerms = prep("SELECT permission FROM user_permissions WHERE app_id = ? AND user_id = ?");

        // user_roles(user_id -> role_name) / role_users(role_name -> user_id)
        userRoles = new Relation(
                prep("INSERT INTO user_roles (app_id, user_id, role_name) VALUES (?, ?, ?)"),
                prep("INSERT INTO role_users (app_id, role_name, user_id) VALUES (?, ?, ?)"),
                prep("DELETE FROM user_roles WHERE app_id = ? AND user_id = ? AND role_name = ?"),
                prep("DELETE FROM role_users WHERE app_id = ? AND role_name = ? AND user_id = ?"),
                prep("SELECT role_name FROM user_roles WHERE app_id = ? AND user_id = ?"),
                prep("SELECT user_id FROM role_users WHERE app_id = ? AND role_name = ?"));
        // group_roles(group_id -> role_name) / role_groups(role_name -> group_id)
        groupRoles = new Relation(
                prep("INSERT INTO group_roles (app_id, group_id, role_name) VALUES (?, ?, ?)"),
                prep("INSERT INTO role_groups (app_id, role_name, group_id) VALUES (?, ?, ?)"),
                prep("DELETE FROM group_roles WHERE app_id = ? AND group_id = ? AND role_name = ?"),
                prep("DELETE FROM role_groups WHERE app_id = ? AND role_name = ? AND group_id = ?"),
                prep("SELECT role_name FROM group_roles WHERE app_id = ? AND group_id = ?"),
                prep("SELECT group_id FROM role_groups WHERE app_id = ? AND role_name = ?"));
        // group_users(group_id -> user_id) / user_groups(user_id -> group_id)
        groupUsers = new Relation(
                prep("INSERT INTO group_users (app_id, group_id, user_id) VALUES (?, ?, ?)"),
                prep("INSERT INTO user_groups (app_id, user_id, group_id) VALUES (?, ?, ?)"),
                prep("DELETE FROM group_users WHERE app_id = ? AND group_id = ? AND user_id = ?"),
                prep("DELETE FROM user_groups WHERE app_id = ? AND user_id = ? AND group_id = ?"),
                prep("SELECT user_id FROM group_users WHERE app_id = ? AND group_id = ?"),
                prep("SELECT group_id FROM user_groups WHERE app_id = ? AND user_id = ?"));
    }

    private PreparedStatement prep(String cql) {
        return session.prepare(SimpleStatement.newInstance(cql).setKeyspace(ks));
    }

    // ---- Built-in role seeding ---------------------------------------------------------------

    /** Records that the app's built-in roles exist. Returns true only for the first caller. */
    public boolean markSeeded(UUID appId) {
        return session.execute(markSeeded.bind(appId, Instant.now())).wasApplied();
    }

    public boolean isSeeded(UUID appId) {
        return session.execute(selectSeeded.bind(appId)).one() != null;
    }

    // ---- Permissions -------------------------------------------------------------------------

    public void grantRolePermission(UUID appId, String role, String permission) {
        session.execute(insertRolePerm.bind(appId, roleName(role), permission));
    }

    public void revokeRolePermission(UUID appId, String role, String permission) {
        session.execute(deleteRolePerm.bind(appId, roleName(role), permission));
    }

    public List<String> listRolePermissions(UUID appId, String role) {
        return strings(session.execute(selectRolePerms.bind(appId, roleName(role))), "permission");
    }

    public void grantUserPermission(UUID appId, UUID userId, String permission) {
        session.execute(insertUserPerm.bind(appId, userId, permission));
    }

    public void revokeUserPermission(UUID appId, UUID userId, String permission) {
        session.execute(deleteUserPerm.bind(appId, userId, permission));
    }

    public List<String> listUserPermissions(UUID appId, UUID userId) {
        return strings(session.execute(selectUserPerms.bind(appId, userId)), "permission");
    }

    // ---- Role assignment and group membership ------------------------------------------------

    public void assignUserRole(UUID appId, UUID userId, String role) {
        link(userRoles, appId, userId, roleName(role));
    }

    public void removeUserRole(UUID appId, UUID userId, String role) {
        unlink(userRoles, appId, userId, roleName(role));
    }

    public List<String> listUserRoles(UUID appId, UUID userId) {
        return strings(session.execute(userRoles.selectFwd().bind(appId, userId)), "role_name");
    }

    public List<UUID> listRoleUsers(UUID appId, String role) {
        return uuids(session.execute(userRoles.selectRev().bind(appId, roleName(role))), "user_id");
    }

    public void assignGroupRole(UUID appId, UUID groupId, String role) {
        link(groupRoles, appId, groupId, roleName(role));
    }

    public void removeGroupRole(UUID appId, UUID groupId, String role) {
        unlink(groupRoles, appId, groupId, roleName(role));
    }

    public List<String> listGroupRoles(UUID appId, UUID groupId) {
        return strings(session.execute(groupRoles.selectFwd().bind(appId, groupId)), "role_name");
    }

    public List<UUID> listRoleGroups(UUID appId, String role) {
        return uuids(session.execute(groupRoles.selectRev().bind(appId, roleName(role))), "group_id");
    }

    public void addGroupUser(UUID appId, UUID groupId, UUID userId) {
        link(groupUsers, appId, groupId, userId);
    }

    public void removeGroupUser(UUID appId, UUID groupId, UUID userId) {
        unlink(groupUsers, appId, groupId, userId);
    }

    public List<UUID> listGroupUsers(UUID appId, UUID groupId) {
        return uuids(session.execute(groupUsers.selectFwd().bind(appId, groupId)), "user_id");
    }

    public List<UUID> listUserGroups(UUID appId, UUID userId) {
        return uuids(session.execute(groupUsers.selectRev().bind(appId, userId)), "group_id");
    }

    // ---- Cascade cleanup ---------------------------------------------------------------------

    /** Removes a role's permissions and every assignment of it to users and groups. */
    public void deleteRole(UUID appId, String role) {
        String name = roleName(role);
        for (UUID userId : listRoleUsers(appId, name)) {
            unlink(userRoles, appId, userId, name);
        }
        for (UUID groupId : listRoleGroups(appId, name)) {
            unlink(groupRoles, appId, groupId, name);
        }
        session.execute(deleteRolePerms.bind(appId, name));
    }

    /** Removes a user's direct permissions, role assignments and group memberships. */
    public void deleteUser(UUID appId, UUID userId) {
        for (String role : listUserRoles(appId, userId)) {
            unlink(userRoles, appId, userId, role);
        }
        for (UUID groupId : listUserGroups(appId, userId)) {
            unlink(groupUsers, appId, groupId, userId);
        }
        session.execute(deleteUserPerms.bind(appId, userId));
    }

    /** Removes a group's role assignments and memberships. */
    public void deleteGroup(UUID appId, UUID groupId) {
        for (String role : listGroupRoles(appId, groupId)) {
            unlink(groupRoles, appId, groupId, role);
        }
        for (UUID userId : listGroupUsers(appId, groupId)) {
            unlink(groupUsers, appId, groupId, userId);
        }
    }

    private void link(Relation r, UUID appId, Object left, Object right) {
        session.execute(BatchStatement.newInstance(DefaultBatchType.LOGGED,
                r.insertFwd().bind(appId, left, right),
                r.insertRev().bind(appId, right, left)));
    }

    private void unlink(Relation r, UUID appId, Object left, Object right) {
        session.execute(BatchStatement.newInstance(DefaultBatchType.LOGGED,
                r.deleteFwd().bind(appId, left, right),
                r.deleteRev().bind(appId, right, left)));
    }

    private static List<String> strings(Iterable<Row> rows, String column) {
        List<String> out = new ArrayList<>();
        for (Row row : rows) {
            out.add(row.getString(column));
        }
        return List.copyOf(out);
    }

    private static List<UUID> uuids(Iterable<Row> rows, String column) {
        List<UUID> out = new ArrayList<>();
        for (Row row : rows) {
            out.add(row.getUuid(column));
        }
        return List.copyOf(out);
    }

    /** Role names are stored lowercased, matching the {@code name} unique key of {@code /roles}. */
    public static String roleName(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new IllegalArgumentException("role name must not be blank");
        }
        return raw.trim().toLowerCase(Locale.ROOT);
    }
}
