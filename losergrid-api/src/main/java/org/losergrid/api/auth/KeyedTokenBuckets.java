package org.losergrid.api.auth;

import java.time.Duration;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongSupplier;

/**
 * A token bucket per key, held in memory on this node. Each bucket holds up to {@code capacity}
 * tokens and refills continuously at {@code capacity / window}, so a full bucket allows a burst
 * of {@code capacity} and a drained one recovers one token every {@code window / capacity}.
 *
 * <p>The map is bounded: when it exceeds {@code maxKeys}, idle (full) buckets are dropped; if it
 * is still full, keys not yet tracked are not limited (fail open for new keys, never for
 * tracked ones).
 */
final class KeyedTokenBuckets {

    private static final class Bucket {
        double tokens;
        long lastNanos;
    }

    private final ConcurrentHashMap<String, Bucket> buckets = new ConcurrentHashMap<>();
    private final int capacity;
    private final double nanosPerToken;
    private final int maxKeys;
    private final LongSupplier clock;

    KeyedTokenBuckets(int capacity, Duration window, int maxKeys, LongSupplier nanoClock) {
        if (capacity < 1) {
            throw new IllegalArgumentException("capacity must be positive");
        }
        this.capacity = capacity;
        this.nanosPerToken = (double) window.toNanos() / capacity;
        this.maxKeys = maxKeys;
        this.clock = nanoClock;
    }

    /** Milliseconds until a token is available for {@code key}; 0 when one is available now. */
    long waitMillis(String key) {
        Bucket b = buckets.get(key);
        if (b == null) {
            return 0;
        }
        synchronized (b) {
            return waitFor(refill(b));
        }
    }

    /** Takes one token and returns 0, or returns the milliseconds to wait and takes nothing. */
    long tryAcquire(String key) {
        Bucket b = bucketFor(key);
        if (b == null) {
            return 0;
        }
        synchronized (b) {
            refill(b);
            long wait = waitFor(b.tokens);
            if (wait == 0) {
                b.tokens -= 1;
            }
            return wait;
        }
    }

    /** Takes one token; the bucket never goes below empty. */
    void consume(String key) {
        Bucket b = bucketFor(key);
        if (b == null) {
            return;
        }
        synchronized (b) {
            refill(b);
            b.tokens = Math.max(0, b.tokens - 1);
        }
    }

    int size() {
        return buckets.size();
    }

    private double refill(Bucket b) {
        long now = clock.getAsLong();
        b.tokens = Math.min(capacity, b.tokens + (now - b.lastNanos) / nanosPerToken);
        b.lastNanos = now;
        return b.tokens;
    }

    private long waitFor(double tokens) {
        if (tokens >= 1) {
            return 0;
        }
        return (long) Math.ceil((1 - tokens) * nanosPerToken / 1_000_000.0);
    }

    private Bucket bucketFor(String key) {
        Bucket existing = buckets.get(key);
        if (existing != null) {
            return existing;
        }
        if (buckets.size() >= maxKeys) {
            sweep();
            if (buckets.size() >= maxKeys) {
                return null;
            }
        }
        return buckets.computeIfAbsent(key, k -> {
            Bucket b = new Bucket();
            b.tokens = capacity;
            b.lastNanos = clock.getAsLong();
            return b;
        });
    }

    private void sweep() {
        buckets.entrySet().removeIf(e -> {
            Bucket b = e.getValue();
            synchronized (b) {
                return refill(b) >= capacity;
            }
        });
    }
}
