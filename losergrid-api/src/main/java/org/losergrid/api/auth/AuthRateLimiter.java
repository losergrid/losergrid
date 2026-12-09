package org.losergrid.api.auth;

import io.vertx.core.http.HttpServerRequest;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import java.util.Locale;
import java.util.function.LongSupplier;
import java.util.function.Supplier;
import org.losergrid.api.config.AuthConfig;
import org.losergrid.core.exception.LoserGridException;
import org.losergrid.core.exception.TooManyRequestsException;

/**
 * Throttles the public token endpoints, per client IP and per target identity, so one address
 * cannot spray many accounts and many addresses cannot hammer one account.
 *
 * <p>Four token-bucket sets, all in memory on this node (see the README for the cluster
 * behavior): "attempts" count every request, "failures" count only rejected credentials. A
 * request is refused with 429 when any of its keys lacks an attempt token or has no failure
 * token left. Successful logins do not refund or reset anything.
 */
@Singleton
public class AuthRateLimiter {

    private final boolean enabled;
    private final boolean trustForwardedFor;
    private final KeyedTokenBuckets ipAttempts;
    private final KeyedTokenBuckets ipFailures;
    private final KeyedTokenBuckets identityAttempts;
    private final KeyedTokenBuckets identityFailures;

    @Inject
    public AuthRateLimiter(AuthConfig config) {
        this(config.rateLimit(), System::nanoTime);
    }

    AuthRateLimiter(AuthConfig.RateLimit c, LongSupplier nanoClock) {
        this.enabled = c.enabled();
        this.trustForwardedFor = c.trustForwardedFor();
        this.ipAttempts = new KeyedTokenBuckets(c.ip().maxAttempts(), c.window(), c.maxKeys(), nanoClock);
        this.ipFailures = new KeyedTokenBuckets(c.ip().maxFailures(), c.window(), c.maxKeys(), nanoClock);
        this.identityAttempts = new KeyedTokenBuckets(c.identity().maxAttempts(), c.window(), c.maxKeys(), nanoClock);
        this.identityFailures = new KeyedTokenBuckets(c.identity().maxFailures(), c.window(), c.maxKeys(), nanoClock);
    }

    /**
     * Runs {@code grant} unless the caller is throttled.
     *
     * @param ip       client address, see {@link #clientIp}
     * @param identity target of the attempt, such as {@code acme/eats:user:dave}, or null when
     *                 the grant has no account name (refresh tokens): only the IP is limited
     */
    public <T> T guard(String ip, String identity, Supplier<T> grant) {
        if (!enabled) {
            return grant.get();
        }
        String ipKey = "ip:" + ip;
        String idKey = identity == null ? null : "id:" + normalize(identity);
        // Check failures first (read-only), then take attempt tokens only if still allowed.
        long wait = Math.max(ipFailures.waitMillis(ipKey), idKey == null ? 0 : identityFailures.waitMillis(idKey));
        if (wait == 0) {
            wait = Math.max(ipAttempts.tryAcquire(ipKey), idKey == null ? 0 : identityAttempts.tryAcquire(idKey));
        }
        if (wait > 0) {
            throw new TooManyRequestsException("Too many authentication attempts; retry later",
                    (wait + 999) / 1000);
        }
        try {
            return grant.get();
        } catch (LoserGridException e) {
            if (isCredentialFailure(e)) {
                ipFailures.consume(ipKey);
                if (idKey != null) {
                    identityFailures.consume(idKey);
                }
            }
            throw e;
        }
    }

    private static boolean isCredentialFailure(LoserGridException e) {
        return e.statusCode() == 401 || "invalid_grant".equals(e.errorCode());
    }

    private static String normalize(String identity) {
        String s = identity.strip().toLowerCase(Locale.ROOT);
        return s.length() > 256 ? s.substring(0, 256) : s;
    }

    /**
     * The caller's address: the socket peer, or, only when {@code trust-forwarded-for} is set,
     * the last {@code X-Forwarded-For} entry (the one our own proxy appended; earlier entries
     * are client-controlled).
     */
    public String clientIp(HttpServerRequest request) {
        String peer = request.remoteAddress() == null ? "unknown" : request.remoteAddress().hostAddress();
        if (!trustForwardedFor) {
            return peer;
        }
        return forwardedClient(request.getHeader("X-Forwarded-For"), peer);
    }

    static String forwardedClient(String header, String peer) {
        if (header == null || header.isBlank()) {
            return peer;
        }
        String[] parts = header.split(",");
        String last = parts[parts.length - 1].strip();
        return last.isEmpty() ? peer : last;
    }
}
