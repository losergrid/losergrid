package org.losergrid.api.auth;

import java.security.Key;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.X509EncodedKeySpec;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.Objects;
import java.util.UUID;
import org.jose4j.jwa.AlgorithmConstraints;
import org.jose4j.jws.AlgorithmIdentifiers;
import org.jose4j.jws.JsonWebSignature;
import org.jose4j.jwt.JwtClaims;
import org.jose4j.jwt.MalformedClaimException;
import org.jose4j.jwt.NumericDate;
import org.jose4j.jwt.consumer.InvalidJwtException;
import org.jose4j.jwt.consumer.JwtConsumer;
import org.jose4j.jwt.consumer.JwtConsumerBuilder;
import org.jose4j.lang.JoseException;
import org.losergrid.core.exception.UnauthorizedException;

/**
 * Issues and verifies signed access tokens (compact JWS).
 *
 * <p>Claims: {@code iss}, {@code sub}, {@code jti}, {@code iat}, {@code exp}, plus {@code type}
 * ({@code admin}, {@code user} or {@code client}), {@code username}, {@code org}, {@code app}
 * and {@code sysadmin} where they apply. Only the configured algorithm is accepted on verify,
 * so {@code alg: none} and algorithm-confusion tokens are rejected.
 */
public final class JwtService {

    private final String issuer;
    private final PrivateKey privateKey;
    private final String algorithm;
    private final String keyId;
    private final JwtConsumer consumer;

    public JwtService(String issuer, PrivateKey privateKey, PublicKey publicKey) {
        this.issuer = Objects.requireNonNull(issuer, "issuer");
        this.privateKey = Objects.requireNonNull(privateKey, "privateKey");
        this.algorithm = algorithmFor(privateKey);
        if (!algorithm.equals(algorithmFor(publicKey))) {
            throw new IllegalArgumentException("JWT private and public keys use different algorithms");
        }
        this.keyId = Integer.toHexString(Objects.hash(Base64.getEncoder().encodeToString(publicKey.getEncoded())));
        this.consumer = new JwtConsumerBuilder()
                .setRequireExpirationTime()
                .setRequireIssuedAt()
                .setRequireSubject()
                .setRequireJwtId()
                .setAllowedClockSkewInSeconds(30)
                .setExpectedIssuer(issuer)
                .setVerificationKey(publicKey)
                .setJwsAlgorithmConstraints(AlgorithmConstraints.ConstraintType.PERMIT, algorithm)
                .build();
    }

    /** Builds a service from PEM keys. */
    public static JwtService fromPem(String issuer, String privatePem, String publicPem) {
        try {
            PrivateKey priv = null;
            PublicKey pub = null;
            byte[] privDer = pemBody(privatePem);
            byte[] pubDer = pemBody(publicPem);
            for (String alg : new String[] {"Ed25519", "RSA"}) {
                try {
                    KeyFactory kf = KeyFactory.getInstance(alg);
                    priv = kf.generatePrivate(new PKCS8EncodedKeySpec(privDer));
                    pub = kf.generatePublic(new X509EncodedKeySpec(pubDer));
                    break;
                } catch (java.security.spec.InvalidKeySpecException ignored) {
                    // try the next algorithm
                }
            }
            if (priv == null) {
                throw new IllegalArgumentException("JWT keys must be Ed25519 or RSA in PEM format");
            }
            return new JwtService(issuer, priv, pub);
        } catch (java.security.GeneralSecurityException e) {
            throw new IllegalArgumentException("Invalid JWT key configuration", e);
        }
    }

    /** Builds a service with a fresh Ed25519 key pair. */
    public static JwtService ephemeral(String issuer) {
        try {
            KeyPair kp = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
            return new JwtService(issuer, kp.getPrivate(), kp.getPublic());
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException("Ed25519 is not available", e);
        }
    }

    public String algorithm() {
        return algorithm;
    }

    /** Signs an access token with the given claims, valid for {@code ttl}. */
    public Issued issue(Principal.Type type, String subject, String username, String org, UUID appId,
                        boolean sysadmin, Duration ttl) {
        return issue(type, subject, username, org, appId, sysadmin, ttl, 0L);
    }

    /** As above, with the principal's session version in the {@code sv} claim (omitted when 0). */
    public Issued issue(Principal.Type type, String subject, String username, String org, UUID appId,
                        boolean sysadmin, Duration ttl, long sessionVersion) {
        Instant now = Instant.now();
        Instant exp = now.plus(ttl);
        String jti = UUID.randomUUID().toString();
        JwtClaims claims = new JwtClaims();
        claims.setIssuer(issuer);
        claims.setSubject(subject);
        claims.setJwtId(jti);
        claims.setIssuedAt(NumericDate.fromSeconds(now.getEpochSecond()));
        claims.setExpirationTime(NumericDate.fromSeconds(exp.getEpochSecond()));
        claims.setClaim("type", type.claim());
        if (username != null) {
            claims.setClaim("username", username);
        }
        if (org != null) {
            claims.setClaim("org", org);
        }
        if (appId != null) {
            claims.setClaim("app", appId.toString());
        }
        if (sysadmin) {
            claims.setClaim("sysadmin", true);
        }
        if (sessionVersion > 0) {
            claims.setClaim("sv", sessionVersion);
        }

        JsonWebSignature jws = new JsonWebSignature();
        jws.setPayload(claims.toJson());
        jws.setKey(privateKey);
        jws.setKeyIdHeaderValue(keyId);
        jws.setAlgorithmHeaderValue(algorithm);
        jws.setHeader("typ", "JWT");
        try {
            return new Issued(jws.getCompactSerialization(), jti, Instant.ofEpochSecond(exp.getEpochSecond()));
        } catch (JoseException e) {
            throw new IllegalStateException("Failed to sign access token", e);
        }
    }

    /** A signed token with its ID and expiry. */
    public record Issued(String token, String jti, Instant expiresAt) {
    }

    /**
     * Verifies signature, issuer and expiry, and returns the caller.
     *
     * @throws UnauthorizedException {@code expired_token} or {@code invalid_token}
     */
    public Principal verify(String token) {
        JwtClaims claims;
        try {
            claims = consumer.processToClaims(token);
        } catch (InvalidJwtException e) {
            if (e.hasExpired()) {
                throw new UnauthorizedException("expired_token", "Access token has expired");
            }
            throw new UnauthorizedException("invalid_token", "Access token is not valid");
        }
        try {
            Principal.Type type = switch (String.valueOf(claims.getClaimValue("type"))) {
                case "admin" -> Principal.Type.ADMIN;
                case "user" -> Principal.Type.USER;
                case "client" -> Principal.Type.CLIENT;
                default -> throw new UnauthorizedException("invalid_token", "Access token has an unknown type");
            };
            String app = claims.getStringClaimValue("app");
            Object sysadmin = claims.getClaimValue("sysadmin");
            Object sv = claims.getClaimValue("sv");
            long sessionVersion = sv instanceof Number n ? n.longValue() : 0L;
            return new Principal(
                    type,
                    claims.getSubject(),
                    claims.getStringClaimValue("username"),
                    claims.getStringClaimValue("org"),
                    app == null ? null : UUID.fromString(app),
                    Boolean.TRUE.equals(sysadmin),
                    claims.getJwtId(),
                    Instant.ofEpochSecond(claims.getExpirationTime().getValue()),
                    sessionVersion);
        } catch (MalformedClaimException | IllegalArgumentException e) {
            throw new UnauthorizedException("invalid_token", "Access token has malformed claims");
        }
    }

    private static String algorithmFor(Key key) {
        return switch (key.getAlgorithm()) {
            case "EdDSA", "Ed25519" -> AlgorithmIdentifiers.EDDSA;
            case "RSA" -> AlgorithmIdentifiers.RSA_USING_SHA256;
            default -> throw new IllegalArgumentException("Unsupported JWT key algorithm: " + key.getAlgorithm());
        };
    }

    private static byte[] pemBody(String pem) {
        String body = pem.replaceAll("-----(BEGIN|END) [A-Z ]+-----", "").replaceAll("\\s", "");
        return Base64.getDecoder().decode(body);
    }
}
