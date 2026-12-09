package org.losergrid.api.auth;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.quarkus.runtime.Startup;
import jakarta.annotation.PostConstruct;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.jboss.logging.Logger;
import org.losergrid.api.config.AuthConfig;
import org.losergrid.api.config.CqlStorage;
import org.losergrid.core.auth.PasswordHasher;
import org.losergrid.core.auth.SecureTokens;
import org.losergrid.core.exception.BadRequestException;
import org.losergrid.core.exception.UnauthorizedException;
import org.losergrid.core.model.Application;
import org.losergrid.core.model.Entity;
import org.losergrid.storage.cql.AuthRepository;
import org.losergrid.storage.cql.AuthRepository.AdminUser;
import org.losergrid.storage.cql.AuthRepository.ClientCredential;
import org.losergrid.storage.cql.AuthRepository.OwnerType;
import org.losergrid.storage.cql.AuthRepository.RefreshToken;

/**
 * OAuth 2.0 grants (password, client_credentials, refresh_token), credential management,
 * access-token verification and revocation.
 */
@Startup
@ApplicationScoped
public class AuthService {

    private static final Logger LOG = Logger.getLogger(AuthService.class);

    private final AuthConfig config;
    private final CqlStorage storage;
    private final ObjectMapper mapper;

    private PasswordHasher hasher;
    private JwtService jwt;
    /** Hash of a random password, verified when a user is missing so timing does not reveal it. */
    private String dummyHash;

    @Inject
    public AuthService(AuthConfig config, CqlStorage storage, ObjectMapper mapper) {
        this.config = config;
        this.storage = storage;
        this.mapper = mapper;
    }

    @PostConstruct
    void init() {
        AuthConfig.PasswordHash ph = config.passwordHash();
        this.hasher = new PasswordHasher(ph.memoryKib(), ph.iterations(), ph.parallelism());
        this.dummyHash = hasher.hash(SecureTokens.generate(16));
        if (config.jwt().privateKey().isPresent() && config.jwt().publicKey().isPresent()) {
            this.jwt = JwtService.fromPem(config.issuer(),
                    config.jwt().privateKey().get(), config.jwt().publicKey().get());
        } else {
            this.jwt = JwtService.ephemeral(config.issuer());
            if (config.enabled()) {
                LOG.warn("losergrid.auth.jwt.private-key is not set: using a temporary Ed25519 key. "
                        + "Tokens will not survive a restart or work across nodes.");
            }
        }

        if (config.enabled() && storage.isEnabled()) {
            bootstrapSuperuser(config.superuser().username(), config.superuser().password(),
                    config.superuser().passwordReset());
        }
    }

    /**
     * Creates the system administrator with the configured password if it does not exist. An
     * existing system administrator keeps its stored password, so a password changed through the
     * API survives restarts. With {@code reset} set, the stored password is overwritten with the
     * configured one (WARN is logged). Does nothing when no password is configured.
     */
    public void bootstrapSuperuser(String username, Optional<String> configuredPassword, boolean reset) {
        if (configuredPassword.isEmpty()) {
            return;
        }
        String password = configuredPassword.get();
        Optional<AdminUser> existing = storage.auth().findAdminUser(username);
        if (existing.isEmpty()) {
            storage.auth().upsertSysadmin(username, hasher.hash(password));
            LOG.infof("System administrator '%s' created from the configured password", username);
        } else if (reset) {
            storage.auth().upsertSysadmin(username, hasher.hash(password));
            // A reset is a password change: end the sessions issued under the old password.
            storage.auth().bumpSessionVersion(adminKey(username));
            LOG.warnf("losergrid.auth.superuser.password-reset is true: overwrote the stored password of "
                    + "system administrator '%s' with the configured password. Set it back to false.", username);
        } else if (!existing.get().sysadmin()) {
            LOG.warnf("User '%s' exists but is not a system administrator, and the configured superuser "
                    + "password is not applied. Set losergrid.auth.superuser.password-reset=true once to "
                    + "make it the system administrator with the configured password.", username);
        }
    }

    public boolean enabled() {
        return config.enabled();
    }

    public PasswordHasher hasher() {
        return hasher;
    }

    // ---- Grants ------------------------------------------------------------------------------

    /** {@code grant_type=password} at {@code /management/token}. */
    public ObjectNode adminPasswordGrant(String username, String password) {
        requireParam(username, "username");
        requireParam(password, "password");
        Optional<AdminUser> user = storage.auth().findAdminUser(username);
        String hash = user.map(AdminUser::passwordHash).orElse(dummyHash);
        if (!hasher.verify(password, hash) || user.isEmpty()) {
            throw new BadRequestException("invalid_grant", "Invalid username or password");
        }
        AdminUser admin = user.get();
        ObjectNode response = tokenResponse(Principal.Type.ADMIN, admin.id().toString(), admin.username(),
                null, null, admin.sysadmin(), true);
        response.set("user", adminJson(admin));
        return response;
    }

    /** {@code grant_type=client_credentials} at {@code /management/token}: org credentials only. */
    public ObjectNode managementClientGrant(String clientId, String clientSecret) {
        ClientCredential cred = verifyClient(clientId, clientSecret);
        if (cred.ownerType() != OwnerType.ORG) {
            throw new UnauthorizedException("invalid_client",
                    "Application credentials must use the application's token endpoint");
        }
        ObjectNode response = tokenResponse(Principal.Type.CLIENT, cred.clientId(), null,
                cred.orgName(), null, false, false);
        response.put("organization", cred.orgName());
        return response;
    }

    /** {@code grant_type=password} at {@code /{org}/{app}/token}. */
    public ObjectNode userPasswordGrant(Application app, Entity user, String password) {
        return userPasswordGrant(app, user, password, null);
    }

    /** As above, with an optional requested {@code ttl} in milliseconds (see {@link #ttlOf}). */
    public ObjectNode userPasswordGrant(Application app, Entity user, String password, String ttl) {
        requireParam(password, "password");
        String hash = user == null ? dummyHash
                : storage.auth().findUserPasswordHash(app.id(), user.uuid()).orElse(dummyHash);
        if (!hasher.verify(password, hash) || user == null || hash.equals(dummyHash)) {
            throw new BadRequestException("invalid_grant", "Invalid username or password");
        }
        String username = usernameOf(user);
        ObjectNode response = tokenResponse(Principal.Type.USER, user.uuid().toString(), username,
                app.orgName(), app.id(), false, true, ttlOf(ttl));
        response.set("user", user.toUsergridJson(mapper));
        return response;
    }

    /**
     * The access token lifetime a client asked for with {@code ttl}, in <b>milliseconds</b> as in
     * Usergrid: never longer than the configured {@code losergrid.auth.access-token-ttl}, which is
     * also the default.
     */
    Duration ttlOf(String requested) {
        Duration max = config.accessTokenTtl();
        if (requested == null || requested.isBlank()) {
            return max;
        }
        long millis;
        try {
            millis = Long.parseLong(requested.trim());
        } catch (NumberFormatException e) {
            throw new BadRequestException("invalid_request", "Parameter 'ttl' must be a number of milliseconds");
        }
        if (millis < 1000) {
            throw new BadRequestException("invalid_request", "Parameter 'ttl' must be at least 1000 (one second)");
        }
        return Duration.ofMillis(Math.min(millis, max.toMillis()));
    }

    /**
     * {@code grant_type=client_credentials} at {@code /{org}/{app}/token}: the app's own
     * credentials, or its organization's credentials.
     */
    public ObjectNode appClientGrant(Application app, String clientId, String clientSecret) {
        return appClientGrant(app, clientId, clientSecret, null);
    }

    /** As above, with an optional requested {@code ttl} in milliseconds (see {@link #ttlOf}). */
    public ObjectNode appClientGrant(Application app, String clientId, String clientSecret, String ttl) {
        ClientCredential cred = verifyClient(clientId, clientSecret);
        boolean ownApp = cred.ownerType() == OwnerType.APP && app.id().equals(cred.appId());
        boolean ownOrg = cred.ownerType() == OwnerType.ORG && app.orgName().equals(cred.orgName());
        if (!ownApp && !ownOrg) {
            throw new UnauthorizedException("invalid_client", "Client is not valid for this application");
        }
        ObjectNode response = tokenResponse(Principal.Type.CLIENT, cred.clientId(), null,
                cred.orgName(), ownApp ? app.id() : null, false, false, ttlOf(ttl));
        response.put("application", app.id().toString());
        return response;
    }

    /**
     * {@code grant_type=refresh_token}. Refresh tokens are single-use: the old one is consumed
     * and a new one is returned.
     *
     * @param app the application for the app token endpoint, or null for {@code /management/token}
     */
    public ObjectNode refreshGrant(String refreshToken, Application app) {
        requireParam(refreshToken, "refresh_token");
        String hash = SecureTokens.sha256Hex(refreshToken);
        RefreshToken stored = storage.auth().findRefreshToken(hash)
                .orElseThrow(() -> new BadRequestException("invalid_grant", "Refresh token is not valid"));
        boolean expectAdmin = app == null;
        boolean isAdmin = Principal.Type.ADMIN.claim().equals(stored.tokenType());
        if (expectAdmin != isAdmin || (!expectAdmin && !app.id().equals(stored.appId()))) {
            throw new BadRequestException("invalid_grant", "Refresh token is not valid for this endpoint");
        }
        if (stored.sessionVersion() < storage.auth().sessionVersion(
                sessionKey(Principal.Type.fromClaim(stored.tokenType()), stored.username(), stored.appId(),
                        stored.subjectId()))) {
            storage.auth().consumeRefreshToken(hash);
            throw new BadRequestException("invalid_grant", "Refresh token is no longer valid");
        }
        if (!storage.auth().consumeRefreshToken(hash)) {
            throw new BadRequestException("invalid_grant", "Refresh token has already been used");
        }
        if (isAdmin) {
            AdminUser admin = storage.auth().findAdminUser(stored.username())
                    .orElseThrow(() -> new BadRequestException("invalid_grant", "User no longer exists"));
            ObjectNode response = tokenResponse(Principal.Type.ADMIN, admin.id().toString(),
                    admin.username(), null, null, admin.sysadmin(), true);
            response.set("user", adminJson(admin));
            return response;
        }
        Entity user = storage.entities().findById(app.id(), "users", UUID.fromString(stored.subjectId()))
                .orElseThrow(() -> new BadRequestException("invalid_grant", "User no longer exists"));
        ObjectNode response = tokenResponse(Principal.Type.USER, user.uuid().toString(), usernameOf(user),
                app.orgName(), app.id(), false, true);
        response.set("user", user.toUsergridJson(mapper));
        return response;
    }

    /**
     * Revokes an access token or a refresh token. Unknown or invalid tokens are ignored, as
     * RFC 7009 requires.
     */
    public void revoke(String token) {
        if (token == null || token.isBlank()) {
            throw new BadRequestException("invalid_request", "Parameter 'token' is required");
        }
        if (token.chars().filter(c -> c == '.').count() == 2) {
            try {
                Principal p = jwt.verify(token);
                long remaining = Duration.between(Instant.now(), p.expiresAt()).toSeconds() + 60;
                storage.auth().revokeAccessToken(p.jti(), (int) Math.min(Integer.MAX_VALUE, remaining));
            } catch (UnauthorizedException ignored) {
                // Expired or invalid tokens need no revocation.
            }
            return;
        }
        storage.auth().consumeRefreshToken(SecureTokens.sha256Hex(token));
    }

    /**
     * Revokes an access or refresh token that must belong to the given app user; a token of
     * someone else is refused so one user cannot log another out.
     */
    public void revokeUserToken(String token, UUID userId) {
        if (token == null || token.isBlank()) {
            throw new BadRequestException("invalid_request", "Parameter 'token' is required");
        }
        if (token.chars().filter(c -> c == '.').count() == 2) {
            Principal p = jwt.verify(token);
            if (p.type() != Principal.Type.USER || !userId.toString().equals(p.subjectId())) {
                throw new BadRequestException("invalid_request", "The token does not belong to this user");
            }
        }
        revoke(token);
    }

    // ---- Token verification ------------------------------------------------------------------

    /** Verifies a bearer token and checks that it has not been revoked. */
    public Principal authenticate(String bearerToken) {
        Principal p = jwt.verify(bearerToken);
        if (storage.auth().isAccessTokenRevoked(p.jti())) {
            throw new UnauthorizedException("invalid_token", "Access token has been revoked");
        }
        String key = sessionKey(p.type(), p.username(), p.appId(), p.subjectId());
        if (key != null && p.sessionVersion() < storage.auth().sessionVersion(key)) {
            throw new UnauthorizedException("invalid_token", "Access token has been revoked");
        }
        return p;
    }

    // ---- Session invalidation ----------------------------------------------------------------

    /**
     * Every admin and app-user token carries the principal's session version ({@code sv}); the
     * version lives in {@code session_versions} and is read from Cassandra on each authenticated
     * request and refresh (one partition read, never cached, so a bump takes effect on every
     * node as soon as the write is visible at the driver's consistency level). Bumping it ends
     * all access and refresh tokens issued before.
     */
    static String adminKey(String username) {
        return "admin:" + AuthRepository.normalizeUsername(username);
    }

    static String userKey(UUID appId, UUID userId) {
        return "user:" + appId + ":" + userId;
    }

    /** The session version key of a token holder; null for clients, which are not versioned. */
    private static String sessionKey(Principal.Type type, String username, UUID appId, String subjectId) {
        return switch (type) {
            case ADMIN -> username == null ? null : adminKey(username);
            case USER -> appId == null || subjectId == null ? null : userKey(appId, UUID.fromString(subjectId));
            default -> null;
        };
    }

    private long currentVersion(Principal.Type type, String username, UUID appId, String subjectId) {
        String key = sessionKey(type, username, appId, subjectId);
        return key == null ? 0L : storage.auth().sessionVersion(key);
    }

    /** Ends every access and refresh token of an admin user. */
    public void invalidateAdminSessions(String username) {
        storage.auth().bumpSessionVersion(adminKey(username));
    }

    /** Ends every access and refresh token of an app user (password change, deletion, revoke-all). */
    public void invalidateUserSessions(UUID appId, UUID userId) {
        storage.auth().bumpSessionVersion(userKey(appId, userId));
    }

    /** Replaces an admin user's password and ends all of that admin's sessions. */
    public void setAdminPassword(String username, String newPassword) {
        validatePassword(newPassword);
        storage.auth().updateAdminPassword(username, hasher.hash(newPassword));
        invalidateAdminSessions(username);
    }

    // ---- Credentials -------------------------------------------------------------------------

    /** A newly generated client credential. The secret is returned once and never stored. */
    public record NewCredential(String clientId, String clientSecret) {
    }

    /** Generates new client credentials for an org or app, replacing any previous ones. */
    public NewCredential rotateClientCredentials(OwnerType ownerType, String orgName, UUID appId) {
        String prefix = ownerType == OwnerType.ORG ? "b3U6" : "YXA6";
        String clientId = prefix + SecureTokens.generate(18);
        String secret = (ownerType == OwnerType.ORG ? "b3U6" : "YXA6") + SecureTokens.generate(32);
        storage.auth().replaceClientCredential(ownerType, orgName, appId, clientId, SecureTokens.sha256Hex(secret));
        return new NewCredential(clientId, secret);
    }

    /**
     * Changes an app user's password after checking the old one (Usergrid's
     * {@code PUT /users/{user}/password}). Pass {@code null} as the old password to skip the check,
     * which only administrators may do.
     */
    public void changeUserPassword(UUID appId, UUID userId, String oldPassword, String newPassword) {
        requireParam(newPassword, "newpassword");
        if (oldPassword != null) {
            String hash = storage.auth().findUserPasswordHash(appId, userId).orElse(dummyHash);
            if (!hasher.verify(oldPassword, hash) || hash.equals(dummyHash)) {
                throw new BadRequestException("auth_invalid_username_or_password", "Old password is not valid");
            }
        }
        setUserPassword(appId, userId, newPassword);
    }

    /** Sets or replaces an app user's password. */
    public void setUserPassword(UUID appId, UUID userId, String password) {
        validatePassword(password);
        storage.auth().setUserPassword(appId, userId, hasher.hash(password));
        invalidateUserSessions(appId, userId);
    }

    /** Creates an admin user with an Argon2id password hash. */
    public AdminUser createAdminUser(String username, String email, String name, String password) {
        requireParam(username, "username");
        validatePassword(password);
        return storage.auth().createAdminUser(username, email, name, hasher.hash(password));
    }

    public ObjectNode adminJson(AdminUser admin) {
        ObjectNode node = mapper.createObjectNode();
        node.put("uuid", admin.id().toString());
        node.put("type", "user");
        node.put("username", admin.username());
        if (admin.email() != null) {
            node.put("email", admin.email());
        }
        if (admin.name() != null) {
            node.put("name", admin.name());
        }
        node.put("created", admin.createdAt().toEpochMilli());
        if (admin.sysadmin()) {
            node.put("sysadmin", true);
        }
        node.set("organizations", mapper.valueToTree(storage.auth().listAdminOrgs(admin.username())));
        return node;
    }

    static void validatePassword(String password) {
        if (password == null || password.isEmpty()) {
            throw new BadRequestException("invalid_password", "password must not be empty");
        }
        if (password.length() > 1024) {
            throw new BadRequestException("invalid_password", "password is too long");
        }
    }

    private ClientCredential verifyClient(String clientId, String clientSecret) {
        requireParam(clientId, "client_id");
        requireParam(clientSecret, "client_secret");
        ClientCredential cred = storage.auth().findClientCredential(clientId)
                .orElseThrow(() -> new UnauthorizedException("invalid_client", "Invalid client credentials"));
        if (!SecureTokens.constantTimeEquals(cred.secretHash(), SecureTokens.sha256Hex(clientSecret))) {
            throw new UnauthorizedException("invalid_client", "Invalid client credentials");
        }
        return cred;
    }

    private ObjectNode tokenResponse(Principal.Type type, String subject, String username, String org,
                                     UUID appId, boolean sysadmin, boolean withRefresh) {
        return tokenResponse(type, subject, username, org, appId, sysadmin, withRefresh, config.accessTokenTtl());
    }

    private ObjectNode tokenResponse(Principal.Type type, String subject, String username, String org,
                                     UUID appId, boolean sysadmin, boolean withRefresh, Duration ttl) {
        long version = currentVersion(type, username, appId, subject);
        JwtService.Issued issued = jwt.issue(type, subject, username, org, appId, sysadmin, ttl, version);
        ObjectNode node = mapper.createObjectNode();
        node.put("access_token", issued.token());
        node.put("token_type", "Bearer");
        node.put("expires_in", ttl.toSeconds());
        if (withRefresh) {
            String refresh = SecureTokens.generate(32);
            storage.auth().storeRefreshToken(new RefreshToken(
                    SecureTokens.sha256Hex(refresh), type.claim(), subject, username, org, appId, Instant.now(), version),
                    (int) Math.min(Integer.MAX_VALUE, config.refreshTokenTtl().toSeconds()));
            node.put("refresh_token", refresh);
        }
        return node;
    }

    static String usernameOf(Entity user) {
        var node = user.properties().get("username");
        return node != null && node.isValueNode() ? node.asText().toLowerCase(java.util.Locale.ROOT) : null;
    }

    private static void requireParam(String value, String name) {
        if (value == null || value.isBlank()) {
            throw new BadRequestException("invalid_request", "Parameter '" + name + "' is required");
        }
    }
}
