package org.losergrid.api.auth;

import java.time.Instant;
import java.util.UUID;

/**
 * The authenticated caller of one request, built from a verified access token.
 *
 * @param type      who the token was issued to
 * @param subjectId admin user UUID, app user UUID, or client ID
 * @param username  admin or app username; null for clients
 * @param orgName   organization of a client token; null for admins and users
 * @param appId     application of an app user or app client token
 * @param sysadmin  true for the system administrator
 * @param jti       token ID, used for revocation
 * @param expiresAt token expiry
 * @param sessionVersion the session version the token was issued under (claim {@code sv}); 0 if absent
 */
public record Principal(
        Type type,
        String subjectId,
        String username,
        String orgName,
        UUID appId,
        boolean sysadmin,
        String jti,
        Instant expiresAt,
        long sessionVersion) {

    public Principal(Type type, String subjectId, String username, String orgName, UUID appId,
                     boolean sysadmin, String jti, Instant expiresAt) {
        this(type, subjectId, username, orgName, appId, sysadmin, jti, expiresAt, 0L);
    }

    /** Token subject type, carried in the JWT {@code type} claim. */
    public enum Type {
        ANONYMOUS, ADMIN, USER, CLIENT;

        public String claim() {
            return name().toLowerCase(java.util.Locale.ROOT);
        }

        /** The type for a {@code type} claim value. */
        public static Type fromClaim(String claim) {
            return valueOf(claim.toUpperCase(java.util.Locale.ROOT));
        }
    }

    public static final Principal ANONYMOUS =
            new Principal(Type.ANONYMOUS, null, null, null, null, false, null, null);

    public boolean isAnonymous() {
        return type == Type.ANONYMOUS;
    }

    /** Returns the app user ID for a user token. */
    public UUID userId() {
        return type == Type.USER ? UUID.fromString(subjectId) : null;
    }
}
