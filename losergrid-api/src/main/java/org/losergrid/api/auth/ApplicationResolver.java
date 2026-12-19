package org.losergrid.api.auth;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.context.ContextNotActiveException;
import jakarta.inject.Inject;
import java.time.Duration;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BiFunction;
import java.util.function.Function;
import java.util.function.LongSupplier;
import org.losergrid.api.config.AuthConfig;
import org.losergrid.api.config.CqlStorage;
import org.losergrid.core.exception.NotFoundException;
import org.losergrid.core.model.Application;
import org.losergrid.core.model.CollectionNames;

/**
 * Resolves tenant {@link Application} metadata with a per-node TTL cache and per-request reuse
 * via {@link RequestAuth}.
 *
 * <p>Applications are immutable once created, so caching present lookups avoids hitting Cassandra
 * on every request (previously twice per app-data request: once in {@link AuthFilter} and again in
 * the resource method). Misses are never cached so newly created applications are visible
 * immediately on every node.
 */
@ApplicationScoped
public class ApplicationResolver {

    static final int DEFAULT_MAX_ENTRIES = 10_000;

    private final BiFunction<String, String, Optional<Application>> findByName;
    private final Function<UUID, Optional<Application>> findById;
    private final long ttlNanos;
    private final int maxEntries;
    private final LongSupplier nanoTime;
    private final RequestAuth requestAuth;

    private final Map<String, CachedApp> byNameCache = new ConcurrentHashMap<>();
    private final Map<UUID, CachedApp> byIdCache = new ConcurrentHashMap<>();

    private record CachedApp(Application app, long loadedAtNanos) {
    }

    @Inject
    public ApplicationResolver(CqlStorage storage, AuthConfig config, RequestAuth requestAuth) {
        this(
                (org, app) -> storage.tenants().findApplication(org, app),
                id -> storage.tenants().findApplicationById(id),
                config.appCacheTtl(),
                DEFAULT_MAX_ENTRIES,
                System::nanoTime,
                requestAuth);
    }

    ApplicationResolver(
            BiFunction<String, String, Optional<Application>> findByName,
            Function<UUID, Optional<Application>> findById,
            Duration ttl,
            int maxEntries,
            LongSupplier nanoTime,
            RequestAuth requestAuth) {
        this.findByName = Objects.requireNonNull(findByName, "findByName");
        this.findById = Objects.requireNonNull(findById, "findById");
        this.ttlNanos = ttl == null ? 0L : Math.max(0L, ttl.toNanos());
        this.maxEntries = Math.max(1, maxEntries);
        this.nanoTime = Objects.requireNonNull(nanoTime, "nanoTime");
        this.requestAuth = requestAuth;
    }

    /**
     * Resolves an application by org and app name, reusing the application already resolved for
     * the current request when present, then the per-node cache, then Cassandra.
     *
     * @throws NotFoundException when the application does not exist
     */
    public Application require(String rawOrgName, String rawAppName) {
        return find(rawOrgName, rawAppName)
                .orElseThrow(() -> new NotFoundException("application_not_found",
                        "Application '" + rawOrgName + "/" + rawAppName + "' not found"));
    }

    /** Looks up an application by org and app name, caching present results per node and per request. */
    public Optional<Application> find(String rawOrgName, String rawAppName) {
        Application fromRequest = currentRequestApp();
        if (fromRequest != null
                && rawOrgName != null
                && rawAppName != null
                && fromRequest.orgName().equalsIgnoreCase(rawOrgName)
                && fromRequest.name().equalsIgnoreCase(rawAppName)) {
            return Optional.of(fromRequest);
        }

        String orgName = CollectionNames.normalizeOrgName(rawOrgName);
        String appName = CollectionNames.normalizeTenantSlug(rawAppName, "application");
        String key = cacheKey(orgName, appName);

        long now = nanoTime.getAsLong();
        if (ttlNanos > 0) {
            CachedApp cached = byNameCache.get(key);
            if (cached != null) {
                if (now - cached.loadedAtNanos() < ttlNanos) {
                    setCurrentRequestApp(cached.app());
                    return Optional.of(cached.app());
                }
                byNameCache.remove(key, cached);
            }
        }

        Optional<Application> loaded = findByName.apply(orgName, appName);
        if (loaded.isPresent()) {
            Application app = loaded.get();
            if (ttlNanos > 0) {
                put(app, now);
            }
            setCurrentRequestApp(app);
        }
        return loaded;
    }

    /** Looks up an application by UUID, using the per-node cache. */
    public Optional<Application> findById(UUID appId) {
        Objects.requireNonNull(appId, "appId");
        long now = nanoTime.getAsLong();
        if (ttlNanos > 0) {
            CachedApp cached = byIdCache.get(appId);
            if (cached != null) {
                if (now - cached.loadedAtNanos() < ttlNanos) {
                    return Optional.of(cached.app());
                }
                byIdCache.remove(appId, cached);
            }
        }

        Optional<Application> loaded = findById.apply(appId);
        if (loaded.isPresent() && ttlNanos > 0) {
            put(loaded.get(), now);
        }
        return loaded;
    }

    /** Resolves an application by UUID or throws {@link NotFoundException}. */
    public Application requireById(UUID appId) {
        return findById(appId)
                .orElseThrow(() -> new NotFoundException("application_not_found",
                        "Application '" + appId + "' not found"));
    }

    /** Removes one application from the per-node caches. */
    public void invalidate(Application app) {
        if (app == null) {
            return;
        }
        byNameCache.remove(cacheKey(app.orgName(), app.name()));
        byIdCache.remove(app.id());
    }

    /** Clears all entries from the per-node caches. */
    public void clear() {
        byNameCache.clear();
        byIdCache.clear();
    }

    private void put(Application app, long now) {
        if (byNameCache.size() >= maxEntries) {
            evictExpired(now);
            if (byNameCache.size() >= maxEntries) {
                byNameCache.clear();
                byIdCache.clear();
            }
        }
        CachedApp entry = new CachedApp(app, now);
        byNameCache.put(cacheKey(app.orgName(), app.name()), entry);
        byIdCache.put(app.id(), entry);
    }

    private void evictExpired(long now) {
        byNameCache.entrySet().removeIf(e -> now - e.getValue().loadedAtNanos() >= ttlNanos);
        byIdCache.entrySet().removeIf(e -> now - e.getValue().loadedAtNanos() >= ttlNanos);
    }

    private Application currentRequestApp() {
        if (requestAuth == null) {
            return null;
        }
        try {
            return requestAuth.application();
        } catch (ContextNotActiveException ignored) {
            return null;
        }
    }

    private void setCurrentRequestApp(Application app) {
        if (requestAuth == null) {
            return;
        }
        try {
            requestAuth.setApplication(app);
        } catch (ContextNotActiveException ignored) {
            // Outside an HTTP request context (e.g. background task or unit test).
        }
    }

    private static String cacheKey(String orgName, String appName) {
        return orgName + "/" + appName;
    }
}
