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
import java.util.Optional;
import java.util.UUID;
import org.losergrid.core.exception.ConflictException;

/**
 * Pure CQL repository for admin users, org membership, OAuth client credentials,
 * app user passwords, refresh tokens and access-token revocations.
 */
public final class AuthRepository {

    /** Management user. {@code passwordHash} is Argon2id in PHC format. */
    public record AdminUser(
            UUID id, String username, String email, String name,
            String passwordHash, boolean sysadmin, Instant createdAt) {
    }

    /** Owner of a set of client credentials. */
    public enum OwnerType { ORG, APP }

    /** OAuth client credential. Only the SHA-256 of the secret is stored. */
    public record ClientCredential(
            String clientId, String secretHash, OwnerType ownerType,
            String orgName, UUID appId, Instant createdAt) {
    }

    /** Stored refresh token, keyed by the SHA-256 of the opaque token. */
    public record RefreshToken(
            String tokenHash, String tokenType, String subjectId, String username,
            String orgName, UUID appId, Instant issuedAt, long sessionVersion) {

        public RefreshToken(String tokenHash, String tokenType, String subjectId, String username,
                            String orgName, UUID appId, Instant issuedAt) {
            this(tokenHash, tokenType, subjectId, username, orgName, appId, issuedAt, 0L);
        }
    }

    private final CqlSession session;
    private final CqlIdentifier ks;

    private final PreparedStatement insertAdmin;
    private final PreparedStatement upsertAdmin;
    private final PreparedStatement selectAdmin;
    private final PreparedStatement updateAdminPassword;
    private final PreparedStatement insertOrgAdmin;
    private final PreparedStatement insertAdminOrg;
    private final PreparedStatement deleteOrgAdmin;
    private final PreparedStatement deleteAdminOrg;
    private final PreparedStatement selectOrgAdmin;
    private final PreparedStatement selectOrgAdmins;
    private final PreparedStatement selectAdminOrgs;

    private final PreparedStatement insertCredential;
    private final PreparedStatement insertCredentialOwner;
    private final PreparedStatement selectCredential;
    private final PreparedStatement selectOwnerCredentials;
    private final PreparedStatement deleteCredential;
    private final PreparedStatement deleteCredentialOwner;

    private final PreparedStatement upsertUserPassword;
    private final PreparedStatement selectUserPassword;
    private final PreparedStatement deleteUserPassword;

    private final PreparedStatement insertRefresh;
    private final PreparedStatement selectRefresh;
    private final PreparedStatement deleteRefreshIfExists;
    private final PreparedStatement insertRevoked;
    private final PreparedStatement selectRevoked;
    private final PreparedStatement selectSessionVersion;
    private final PreparedStatement insertSessionVersion;
    private final PreparedStatement casSessionVersion;

    public AuthRepository(CqlSession session, String keyspace) {
        this.session = Objects.requireNonNull(session, "session");
        this.ks = CqlIdentifier.fromInternal(Objects.requireNonNull(keyspace, "keyspace"));

        String adminCols = "username, user_id, email, name, password_hash, sysadmin, created_at";
        insertAdmin = prep("INSERT INTO admin_users (" + adminCols + ") VALUES (?, ?, ?, ?, ?, ?, ?) IF NOT EXISTS");
        upsertAdmin = prep("INSERT INTO admin_users (" + adminCols + ") VALUES (?, ?, ?, ?, ?, ?, ?)");
        selectAdmin = prep("SELECT " + adminCols + " FROM admin_users WHERE username = ?");
        updateAdminPassword = prep("UPDATE admin_users SET password_hash = ? WHERE username = ? IF EXISTS");
        insertOrgAdmin = prep("INSERT INTO org_admins (org_name, username, added_at) VALUES (?, ?, ?)");
        insertAdminOrg = prep("INSERT INTO admin_orgs (username, org_name) VALUES (?, ?)");
        deleteOrgAdmin = prep("DELETE FROM org_admins WHERE org_name = ? AND username = ?");
        deleteAdminOrg = prep("DELETE FROM admin_orgs WHERE username = ? AND org_name = ?");
        selectOrgAdmin = prep("SELECT username FROM org_admins WHERE org_name = ? AND username = ?");
        selectOrgAdmins = prep("SELECT username FROM org_admins WHERE org_name = ?");
        selectAdminOrgs = prep("SELECT org_name FROM admin_orgs WHERE username = ?");

        insertCredential = prep("INSERT INTO client_credentials "
                + "(client_id, secret_hash, owner_type, org_name, app_id, created_at) VALUES (?, ?, ?, ?, ?, ?)");
        insertCredentialOwner = prep("INSERT INTO client_credentials_by_owner (owner_key, client_id) VALUES (?, ?)");
        selectCredential = prep("SELECT client_id, secret_hash, owner_type, org_name, app_id, created_at "
                + "FROM client_credentials WHERE client_id = ?");
        selectOwnerCredentials = prep("SELECT client_id FROM client_credentials_by_owner WHERE owner_key = ?");
        deleteCredential = prep("DELETE FROM client_credentials WHERE client_id = ?");
        deleteCredentialOwner = prep("DELETE FROM client_credentials_by_owner WHERE owner_key = ? AND client_id = ?");

        upsertUserPassword = prep("INSERT INTO user_credentials (app_id, user_id, password_hash, updated_at) "
                + "VALUES (?, ?, ?, ?)");
        selectUserPassword = prep("SELECT password_hash FROM user_credentials WHERE app_id = ? AND user_id = ?");
        deleteUserPassword = prep("DELETE FROM user_credentials WHERE app_id = ? AND user_id = ?");

        insertRefresh = prep("INSERT INTO refresh_tokens "
                + "(token_hash, token_type, subject_id, username, org_name, app_id, issued_at, session_version) "
                + "VALUES (?, ?, ?, ?, ?, ?, ?, ?) USING TTL ?");
        selectRefresh = prep("SELECT token_hash, token_type, subject_id, username, org_name, app_id, issued_at, "
                + "session_version "
                + "FROM refresh_tokens WHERE token_hash = ?");
        deleteRefreshIfExists = prep("DELETE FROM refresh_tokens WHERE token_hash = ? IF EXISTS");
        insertRevoked = prep("INSERT INTO revoked_tokens (jti, revoked_at) VALUES (?, ?) USING TTL ?");
        selectRevoked = prep("SELECT jti FROM revoked_tokens WHERE jti = ?");
        selectSessionVersion = prep("SELECT version FROM session_versions WHERE principal_key = ?");
        insertSessionVersion = prep("INSERT INTO session_versions (principal_key, version) VALUES (?, ?) IF NOT EXISTS");
        casSessionVersion = prep("UPDATE session_versions SET version = ? WHERE principal_key = ? IF version = ?");
    }

    private PreparedStatement prep(String cql) {
        return session.prepare(SimpleStatement.newInstance(cql).setKeyspace(ks));
    }

    // ---- Admin users -------------------------------------------------------------------------

    /** Creates an admin user. Throws 409 {@code admin_user_exists} if the username is taken. */
    public AdminUser createAdminUser(String rawUsername, String email, String name, String passwordHash) {
        String username = normalizeUsername(rawUsername);
        AdminUser user = new AdminUser(UUID.randomUUID(), username, email, name, passwordHash, false, Instant.now());
        boolean applied = session.execute(insertAdmin.bind(
                user.username(), user.id(), user.email(), user.name(), user.passwordHash(),
                false, user.createdAt())).wasApplied();
        if (!applied) {
            throw new ConflictException("admin_user_exists", "Admin user '" + username + "' already exists");
        }
        return user;
    }

    /** Creates or updates the configured system administrator, keeping its user ID stable. */
    public AdminUser upsertSysadmin(String rawUsername, String passwordHash) {
        String username = normalizeUsername(rawUsername);
        Optional<AdminUser> existing = findAdminUser(username);
        AdminUser user = new AdminUser(
                existing.map(AdminUser::id).orElseGet(UUID::randomUUID),
                username,
                existing.map(AdminUser::email).orElse(null),
                existing.map(AdminUser::name).orElse("System Administrator"),
                passwordHash,
                true,
                existing.map(AdminUser::createdAt).orElseGet(Instant::now));
        session.execute(upsertAdmin.bind(
                user.username(), user.id(), user.email(), user.name(), user.passwordHash(),
                true, user.createdAt()));
        return user;
    }

    public Optional<AdminUser> findAdminUser(String rawUsername) {
        if (rawUsername == null || rawUsername.isBlank()) {
            return Optional.empty();
        }
        Row row = session.execute(selectAdmin.bind(normalizeUsername(rawUsername))).one();
        if (row == null) {
            return Optional.empty();
        }
        return Optional.of(new AdminUser(
                row.getUuid("user_id"),
                row.getString("username"),
                row.getString("email"),
                row.getString("name"),
                row.getString("password_hash"),
                row.getBoolean("sysadmin"),
                row.getInstant("created_at")));
    }

    /** Replaces an admin user's password hash. Returns false if the user does not exist. */
    public boolean updateAdminPassword(String rawUsername, String passwordHash) {
        return session.execute(updateAdminPassword.bind(passwordHash, normalizeUsername(rawUsername))).wasApplied();
    }

    public void addOrgAdmin(String orgName, String rawUsername) {
        String username = normalizeUsername(rawUsername);
        session.execute(BatchStatement.newInstance(DefaultBatchType.LOGGED,
                insertOrgAdmin.bind(orgName, username, Instant.now()),
                insertAdminOrg.bind(username, orgName)));
    }

    public void removeOrgAdmin(String orgName, String rawUsername) {
        String username = normalizeUsername(rawUsername);
        session.execute(BatchStatement.newInstance(DefaultBatchType.LOGGED,
                deleteOrgAdmin.bind(orgName, username),
                deleteAdminOrg.bind(username, orgName)));
    }

    public boolean isOrgAdmin(String orgName, String rawUsername) {
        return session.execute(selectOrgAdmin.bind(orgName, normalizeUsername(rawUsername))).one() != null;
    }

    public List<String> listOrgAdmins(String orgName) {
        List<String> out = new ArrayList<>();
        for (Row row : session.execute(selectOrgAdmins.bind(orgName))) {
            out.add(row.getString("username"));
        }
        return List.copyOf(out);
    }

    public List<String> listAdminOrgs(String rawUsername) {
        List<String> out = new ArrayList<>();
        for (Row row : session.execute(selectAdminOrgs.bind(normalizeUsername(rawUsername)))) {
            out.add(row.getString("org_name"));
        }
        return List.copyOf(out);
    }

    // ---- Client credentials ------------------------------------------------------------------

    /** Stores a new credential for its owner and deletes the owner's previous credentials. */
    public ClientCredential replaceClientCredential(
            OwnerType ownerType, String orgName, UUID appId, String clientId, String secretHash) {
        String ownerKey = ownerKey(ownerType, orgName, appId);
        for (String old : listClientIds(ownerKey)) {
            session.execute(BatchStatement.newInstance(DefaultBatchType.LOGGED,
                    deleteCredential.bind(old),
                    deleteCredentialOwner.bind(ownerKey, old)));
        }
        Instant now = Instant.now();
        session.execute(BatchStatement.newInstance(DefaultBatchType.LOGGED,
                insertCredential.bind(clientId, secretHash, ownerType.name(), orgName, appId, now),
                insertCredentialOwner.bind(ownerKey, clientId)));
        return new ClientCredential(clientId, secretHash, ownerType, orgName, appId, now);
    }

    public Optional<ClientCredential> findClientCredential(String clientId) {
        if (clientId == null || clientId.isBlank()) {
            return Optional.empty();
        }
        Row row = session.execute(selectCredential.bind(clientId)).one();
        if (row == null) {
            return Optional.empty();
        }
        return Optional.of(new ClientCredential(
                row.getString("client_id"),
                row.getString("secret_hash"),
                OwnerType.valueOf(row.getString("owner_type")),
                row.getString("org_name"),
                row.getUuid("app_id"),
                row.getInstant("created_at")));
    }

    public List<String> listClientIds(OwnerType ownerType, String orgName, UUID appId) {
        return listClientIds(ownerKey(ownerType, orgName, appId));
    }

    private List<String> listClientIds(String ownerKey) {
        List<String> out = new ArrayList<>();
        for (Row row : session.execute(selectOwnerCredentials.bind(ownerKey))) {
            out.add(row.getString("client_id"));
        }
        return out;
    }

    private static String ownerKey(OwnerType type, String orgName, UUID appId) {
        return switch (type) {
            case ORG -> "org:" + Objects.requireNonNull(orgName, "orgName");
            case APP -> "app:" + Objects.requireNonNull(appId, "appId");
        };
    }

    // ---- App user passwords ------------------------------------------------------------------

    public void setUserPassword(UUID appId, UUID userId, String passwordHash) {
        session.execute(upsertUserPassword.bind(appId, userId, passwordHash, Instant.now()));
    }

    public Optional<String> findUserPasswordHash(UUID appId, UUID userId) {
        Row row = session.execute(selectUserPassword.bind(appId, userId)).one();
        return row == null ? Optional.empty() : Optional.ofNullable(row.getString("password_hash"));
    }

    public void deleteUserPassword(UUID appId, UUID userId) {
        session.execute(deleteUserPassword.bind(appId, userId));
    }

    // ---- Refresh tokens and revocation -------------------------------------------------------

    public void storeRefreshToken(RefreshToken token, int ttlSeconds) {
        session.execute(insertRefresh.bind(
                token.tokenHash(), token.tokenType(), token.subjectId(), token.username(),
                token.orgName(), token.appId(), token.issuedAt(), token.sessionVersion(), ttlSeconds));
    }

    public Optional<RefreshToken> findRefreshToken(String tokenHash) {
        Row row = session.execute(selectRefresh.bind(tokenHash)).one();
        if (row == null) {
            return Optional.empty();
        }
        return Optional.of(new RefreshToken(
                row.getString("token_hash"),
                row.getString("token_type"),
                row.getString("subject_id"),
                row.getString("username"),
                row.getString("org_name"),
                row.getUuid("app_id"),
                row.getInstant("issued_at"),
                row.isNull("session_version") ? 0L : row.getLong("session_version")));
    }

    /**
     * Deletes a refresh token. Uses LWT so exactly one concurrent caller sees {@code true};
     * this makes refresh tokens single-use.
     */
    public boolean consumeRefreshToken(String tokenHash) {
        return session.execute(deleteRefreshIfExists.bind(tokenHash)).wasApplied();
    }

    /** Marks an access token ID as revoked until it would have expired anyway. */
    public void revokeAccessToken(String jti, int ttlSeconds) {
        session.execute(insertRevoked.bind(jti, Instant.now(), Math.max(1, ttlSeconds)));
    }

    public boolean isAccessTokenRevoked(String jti) {
        return session.execute(selectRevoked.bind(jti)).one() != null;
    }

    // ---- Session versions --------------------------------------------------------------------

    /** The principal's current session version, or 0 if it was never bumped. One partition read. */
    public long sessionVersion(String principalKey) {
        Row row = session.execute(selectSessionVersion.bind(principalKey)).one();
        return row == null || row.isNull("version") ? 0L : row.getLong("version");
    }

    /**
     * Raises the principal's session version to the current time, and always above the previous
     * value (compare-and-set), so tokens issued under an older version stop working. Returns the
     * new version.
     */
    public long bumpSessionVersion(String principalKey) {
        for (int attempt = 0; attempt < 20; attempt++) {
            long current = sessionVersion(principalKey);
            long next = Math.max(System.currentTimeMillis(), current + 1);
            boolean applied = current == 0L
                    ? session.execute(insertSessionVersion.bind(principalKey, next)).wasApplied()
                    : session.execute(casSessionVersion.bind(next, principalKey, current)).wasApplied();
            if (applied) {
                return next;
            }
        }
        throw new IllegalStateException("Could not bump the session version of " + principalKey);
    }

    public static String normalizeUsername(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new IllegalArgumentException("username must not be blank");
        }
        return raw.trim().toLowerCase(Locale.ROOT);
    }
}
