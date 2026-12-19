package org.losergrid.api.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;
import org.losergrid.core.exception.NotFoundException;
import org.losergrid.core.model.Application;

class ApplicationResolverTest {

    @Test
    void cachesPresentLookupAcrossRequestsUntilTtlExpires() {
        Application app = new Application(UUID.randomUUID(), "acme", "eats", Instant.now());
        AtomicInteger calls = new AtomicInteger();
        AtomicLong clock = new AtomicLong(1_000_000_000L);

        ApplicationResolver resolver = new ApplicationResolver(
                (org, name) -> {
                    calls.incrementAndGet();
                    return "acme".equals(org) && "eats".equals(name) ? Optional.of(app) : Optional.empty();
                },
                id -> Optional.empty(),
                Duration.ofSeconds(60),
                100,
                clock::get,
                null);

        assertThat(resolver.require("acme", "eats")).isEqualTo(app);
        assertThat(resolver.require("ACME", "EATS")).isEqualTo(app);
        assertThat(calls.get()).isEqualTo(1);

        // Advance past TTL: cache entry expires and backend is queried again.
        clock.addAndGet(Duration.ofSeconds(61).toNanos());
        assertThat(resolver.require("acme", "eats")).isEqualTo(app);
        assertThat(calls.get()).isEqualTo(2);
    }

    @Test
    void reusesApplicationWithinSingleRequestEvenWhenNodeCacheDisabled() {
        Application app = new Application(UUID.randomUUID(), "acme", "eats", Instant.now());
        AtomicInteger calls = new AtomicInteger();
        RequestAuth requestAuth = new RequestAuth();

        ApplicationResolver resolver = new ApplicationResolver(
                (org, name) -> {
                    calls.incrementAndGet();
                    return Optional.of(app);
                },
                id -> Optional.empty(),
                Duration.ZERO,
                100,
                System::nanoTime,
                requestAuth);

        // First call (e.g. AuthFilter) queries backend and stores on RequestAuth.
        assertThat(resolver.require("acme", "eats")).isEqualTo(app);
        // Second call in the same request (e.g. EntityResource) reuses RequestAuth.
        assertThat(resolver.require("ACME", "Eats")).isEqualTo(app);
        assertThat(calls.get()).isEqualTo(1);
        assertThat(requestAuth.application()).isEqualTo(app);

        // New request with node cache disabled hits backend once again.
        requestAuth.setApplication(null);
        assertThat(resolver.require("acme", "eats")).isEqualTo(app);
        assertThat(calls.get()).isEqualTo(2);
    }

    @Test
    void neverCachesMisses() {
        Application app = new Application(UUID.randomUUID(), "acme", "late", Instant.now());
        Map<String, Application> store = new ConcurrentHashMap<>();
        AtomicInteger calls = new AtomicInteger();

        ApplicationResolver resolver = new ApplicationResolver(
                (org, name) -> {
                    calls.incrementAndGet();
                    return Optional.ofNullable(store.get(org + "/" + name));
                },
                id -> Optional.empty(),
                Duration.ofMinutes(5),
                100,
                System::nanoTime,
                null);

        assertThatThrownBy(() -> resolver.require("acme", "late"))
                .isInstanceOf(NotFoundException.class);
        assertThat(calls.get()).isEqualTo(1);

        // App is created on another node and must be visible immediately.
        store.put("acme/late", app);
        assertThat(resolver.require("acme", "late")).isEqualTo(app);
        assertThat(calls.get()).isEqualTo(2);
    }

    @Test
    void cachesByIdAndBoundsEntriesWithoutClearingLiveCache() {
        Application first = new Application(UUID.randomUUID(), "acme", "one", Instant.now());
        Application second = new Application(UUID.randomUUID(), "acme", "two", Instant.now());
        Application third = new Application(UUID.randomUUID(), "acme", "three", Instant.now());
        Map<String, Application> byName = Map.of(
                "acme/one", first, "acme/two", second, "acme/three", third);
        Map<UUID, Application> byId = Map.of(
                first.id(), first, second.id(), second, third.id(), third);
        AtomicInteger nameCalls = new AtomicInteger();
        AtomicInteger idCalls = new AtomicInteger();

        ApplicationResolver resolver = new ApplicationResolver(
                (org, name) -> {
                    nameCalls.incrementAndGet();
                    return Optional.ofNullable(byName.get(org + "/" + name));
                },
                id -> {
                    idCalls.incrementAndGet();
                    return Optional.ofNullable(byId.get(id));
                },
                Duration.ofMinutes(5),
                2,
                System::nanoTime,
                null);

        // Populating by name also warms the by-id cache.
        assertThat(resolver.require("acme", "one")).isEqualTo(first);
        assertThat(resolver.requireById(first.id())).isEqualTo(first);
        assertThat(nameCalls.get()).isEqualTo(1);
        assertThat(idCalls.get()).isEqualTo(0);

        // Load second (now at capacity 2) and keep it hot, then load third to trigger eviction.
        assertThat(resolver.require("acme", "two")).isEqualTo(second);
        assertThat(resolver.require("acme", "two")).isEqualTo(second);
        assertThat(resolver.require("acme", "three")).isEqualTo(third);
        assertThat(nameCalls.get()).isEqualTo(3);

        // Cache was bounded rather than cleared: at least one of the earlier entries stays cached.
        int callsBefore = nameCalls.get();
        resolver.require("acme", "two");
        resolver.require("acme", "three");
        assertThat(nameCalls.get() - callsBefore).isLessThan(2);
    }
}
