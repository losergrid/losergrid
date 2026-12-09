package org.losergrid.api.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;
import org.losergrid.api.config.AuthConfig;
import org.losergrid.core.exception.BadRequestException;
import org.losergrid.core.exception.TooManyRequestsException;

class AuthRateLimiterTest {

    private final AtomicLong nanos = new AtomicLong();

    private static AuthConfig.RateLimit config(boolean enabled, int ipAttempts, int ipFailures,
                                               int idAttempts, int idFailures) {
        return new AuthConfig.RateLimit() {
            public boolean enabled() { return enabled; }
            public Duration window() { return Duration.ofMinutes(1); }
            public boolean trustForwardedFor() { return false; }
            public int maxKeys() { return 1000; }
            public Ip ip() {
                return new Ip() {
                    public int maxAttempts() { return ipAttempts; }
                    public int maxFailures() { return ipFailures; }
                };
            }
            public Identity identity() {
                return new Identity() {
                    public int maxAttempts() { return idAttempts; }
                    public int maxFailures() { return idFailures; }
                };
            }
        };
    }

    private AuthRateLimiter limiter(int ipAttempts, int ipFailures, int idAttempts, int idFailures) {
        return new AuthRateLimiter(config(true, ipAttempts, ipFailures, idAttempts, idFailures), nanos::get);
    }

    private static String ok() {
        return "ok";
    }

    private static String fail() {
        throw new BadRequestException("invalid_grant", "Invalid username or password");
    }

    private static void failedLogin(AuthRateLimiter l, String ip, String id) {
        assertThatThrownBy(() -> l.guard(ip, id, AuthRateLimiterTest::fail))
                .isInstanceOf(BadRequestException.class);
    }

    private void advance(Duration d) {
        nanos.addAndGet(d.toNanos());
    }

    @Test
    void burstOfFailuresForOneIdentityIsThenRefused() {
        AuthRateLimiter l = limiter(1000, 1000, 1000, 5);
        for (int i = 0; i < 5; i++) {
            failedLogin(l, "1.1.1.1", "app:user:dave");
        }
        assertThatThrownBy(() -> l.guard("1.1.1.1", "app:user:dave", AuthRateLimiterTest::ok))
                .isInstanceOfSatisfying(TooManyRequestsException.class, e -> {
                    assertThat(e.statusCode()).isEqualTo(429);
                    assertThat(e.errorCode()).isEqualTo("too_many_requests");
                    assertThat(e.retryAfterSeconds()).isBetween(1L, 12L);
                });
    }

    @Test
    void refusedRequestsDoNotRunTheGrant() {
        AuthRateLimiter l = limiter(1000, 1000, 1000, 1);
        failedLogin(l, "1.1.1.1", "u");
        int[] calls = {0};
        assertThatThrownBy(() -> l.guard("1.1.1.1", "u", () -> calls[0]++))
                .isInstanceOf(TooManyRequestsException.class);
        assertThat(calls[0]).isZero();
    }

    @Test
    void recoversAsTheBucketRefills() {
        AuthRateLimiter l = limiter(1000, 1000, 1000, 5);
        for (int i = 0; i < 5; i++) {
            failedLogin(l, "1.1.1.1", "u");
        }
        assertThatThrownBy(() -> l.guard("1.1.1.1", "u", AuthRateLimiterTest::ok))
                .isInstanceOf(TooManyRequestsException.class);
        advance(Duration.ofSeconds(5)); // 5 per minute: one token per 12 s
        assertThatThrownBy(() -> l.guard("1.1.1.1", "u", AuthRateLimiterTest::ok))
                .isInstanceOf(TooManyRequestsException.class);
        advance(Duration.ofSeconds(8));
        assertThat(l.guard("1.1.1.1", "u", AuthRateLimiterTest::ok)).isEqualTo("ok");
    }

    @Test
    void oneIpSprayingManyAccountsIsStoppedByTheIpKey() {
        AuthRateLimiter l = limiter(1000, 5, 1000, 5);
        for (int i = 0; i < 5; i++) {
            failedLogin(l, "6.6.6.6", "user" + i);
        }
        assertThatThrownBy(() -> l.guard("6.6.6.6", "fresh-user", AuthRateLimiterTest::ok))
                .isInstanceOf(TooManyRequestsException.class);
        // Another address is unaffected.
        assertThat(l.guard("7.7.7.7", "fresh-user", AuthRateLimiterTest::ok)).isEqualTo("ok");
    }

    @Test
    void manyIpsHammeringOneAccountAreStoppedByTheIdentityKey() {
        AuthRateLimiter l = limiter(1000, 1000, 1000, 5);
        for (int i = 0; i < 5; i++) {
            failedLogin(l, "10.0.0." + i, "app:user:victim");
        }
        assertThatThrownBy(() -> l.guard("10.0.0.99", "app:user:victim", AuthRateLimiterTest::ok))
                .isInstanceOf(TooManyRequestsException.class);
        // Another account from the same fresh address still works.
        assertThat(l.guard("10.0.0.99", "app:user:other", AuthRateLimiterTest::ok)).isEqualTo("ok");
    }

    @Test
    void totalAttemptsAreLimitedEvenWhenSuccessful() {
        AuthRateLimiter l = limiter(1000, 1000, 3, 1000);
        for (int i = 0; i < 3; i++) {
            assertThat(l.guard("1.1.1.1", "u", AuthRateLimiterTest::ok)).isEqualTo("ok");
        }
        assertThatThrownBy(() -> l.guard("1.1.1.1", "u", AuthRateLimiterTest::ok))
                .isInstanceOf(TooManyRequestsException.class);
    }

    @Test
    void identityKeysAreCaseInsensitiveAndScopedPerApp() {
        AuthRateLimiter l = limiter(1000, 1000, 1000, 2);
        failedLogin(l, "1.1.1.1", "acme/a:user:Dave");
        failedLogin(l, "1.1.1.2", "acme/a:user:dave");
        assertThatThrownBy(() -> l.guard("1.1.1.3", "acme/a:user:DAVE", AuthRateLimiterTest::ok))
                .isInstanceOf(TooManyRequestsException.class);
        assertThat(l.guard("1.1.1.3", "acme/b:user:dave", AuthRateLimiterTest::ok)).isEqualTo("ok");
    }

    @Test
    void identityLessGrantsAreLimitedByIpOnly() {
        AuthRateLimiter l = limiter(1000, 2, 1000, 1);
        failedLogin(l, "1.1.1.1", null);
        failedLogin(l, "1.1.1.1", null);
        assertThatThrownBy(() -> l.guard("1.1.1.1", null, AuthRateLimiterTest::ok))
                .isInstanceOf(TooManyRequestsException.class);
    }

    @Test
    void disabledLimiterNeverRefuses() {
        AuthRateLimiter l = new AuthRateLimiter(config(false, 1, 1, 1, 1), nanos::get);
        for (int i = 0; i < 10; i++) {
            failedLogin(l, "1.1.1.1", "u");
        }
        assertThat(l.guard("1.1.1.1", "u", AuthRateLimiterTest::ok)).isEqualTo("ok");
    }

    @Test
    void forwardedForUsesTheLastEntry() {
        assertThat(AuthRateLimiter.forwardedClient("9.9.9.9, 8.8.8.8", "peer")).isEqualTo("8.8.8.8");
        assertThat(AuthRateLimiter.forwardedClient(null, "peer")).isEqualTo("peer");
        assertThat(AuthRateLimiter.forwardedClient(" ", "peer")).isEqualTo("peer");
    }

    @Test
    void trackedKeysAreBoundedAndIdleOnesSwept() {
        KeyedTokenBuckets b = new KeyedTokenBuckets(2, Duration.ofMinutes(1), 3, nanos::get);
        for (int i = 0; i < 3; i++) {
            b.consume("k" + i);
        }
        assertThat(b.size()).isEqualTo(3);
        b.consume("overflow"); // map full of non-idle buckets: not tracked
        assertThat(b.size()).isEqualTo(3);
        assertThat(b.tryAcquire("overflow")).isZero();
        advance(Duration.ofMinutes(2)); // all refilled, so idle
        b.consume("overflow");
        assertThat(b.size()).isEqualTo(1);
    }
}
