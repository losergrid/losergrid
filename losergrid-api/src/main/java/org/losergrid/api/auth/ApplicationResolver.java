package org.losergrid.api.auth;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.github.benmanes.caffeine.cache.Ticker;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.context.ContextNotActiveException;
import jakarta.inject.Inject;
import java.time.Duration;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.Executor;
import java.util.function.BiFunction;
import java.util.function.Function;
import java.util.function.LongSupplier;
import org.losergrid.api.config.AuthConfig;
import org.losergrid.api.config.CqlStorage;
import org.losergrid.core.exception.NotFoundException;
import org.losergrid.core.model.Application;
import org.losergrid.core.model.CollectionNames;

/**
 * Resolves tenant {@link Application} metadata with a per-node bounded TTL cache and per-request
 * reuse via {@link RequestAuth}.
 *
 * <p>Applications are immutable once created (see {@link org.losergrid.storage.cql.TenantRepository}),
 * so caching present lookups avoids hitting Cassandra on every request (previously twice per
 * app-data request: once in {@link AuthFilter} and again in the resource method). Misses are never
 * cached so newly created applications are visible immediately on every node.
 */
@ApplicationScoped
public class ApplicationResolver {

    static final int DEFAULT_MAX_ENTRIES = 10_000;

    private final BiFunction<String, String, Optional<Application>> findByName;
    private final Function<UUID, Optional<Application>> findById;
    private final Cache<String, Application> byNameCache;
    private final Cache<UUID, Application> byIdCache;
    private final RequestAuth requestAuth;

    @Inject
    public ApplicationResolver(CqlStorage storage, AuthConfig config, RequestAuth requestAuth) {
        this(
                (org, app) -> storage.tenants().findApplication(org, app),
                id -> storage.tenants().findApplicationById(id),
                config.appCacheTtl(),
                DEFAULT_MAX_ENTRIES,
                System::nanoTime,
                null,
                requestAuth);
    }

    ApplicationResolver(
            BiFunction<String, String, Optional<Application>> findByName,
            Function<UUID, Optional<Application>> findById,
            Duration ttl,
            int maxEntries,
            LongSupplier nanoTime,
            RequestAuth requestAuth) {
        this(findByName, findById, ttl, maxEntries, nanoTime, Runnable::run, requestAuth);
    }

    private ApplicationResolver(
            BiFunction<String, String, Optional<Application>> findByName,
            Function<UUID, Optional<Application>> findById,
            Duration ttl,
            int maxEntries,
            LongSupplier nanoTime,
            Executor cacheExecutor,
            RequestAuth requestAuth) {
        this.findByName = Objects.requireNonNull(findByName, "findByName");
        this.findById = Objects.requireNonNull(findById, "findById");
        Objects.requireNonNull(nanoTime, "nanoTime");
        this.requestAuth = requestAuth;

        long ttlNanos = ttl == null ? 0L : Math.max(0L, ttl.toNanos());
        if (ttlNanos > 0) {
            Ticker ticker = nanoTime::getAsLong;
            int limit = Math.max(1, maxEntries);
            this.byNameCache = buildCache(limit, ttl, ticker, cacheExecutor);
            this.byIdCache = buildCache(limit, ttl, ticker, cacheExecutor);
        } else {
            this.byNameCache = null;
            this.byIdCache = null;
        }
    }

    private static <K> Cache<K, Application> buildCache(
            int maxEntries, Duration ttl, Ticker ticker, Executor executor) {
        Caffeine<Object, Object> builder = Caffeine.newBuilder()
                .maximumSize(maxEntries)
                .expireAfterWrite(ttl)
                .ticker(ticker);
        if (executor != null) {
            builder.executor(executor);
        }
        return builder.build();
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

        if (byNameCache != null) {
            Application cached = byNameCache.getIfPresent(key);
            if (cached != null) {
                setCurrentRequestApp(cached);
                return Optional.of(cached);
            }
        }

        Optional<Application> loaded = findByName.apply(orgName, appName);
        if (loaded.isPresent()) {
            Application app = loaded.get();
            cache(app);
            setCurrentRequestApp(app);
        }
        return loaded;
    }

    /** Looks up an application by UUID, using the per-node cache. */
    public Optional<Application> findById(UUID appId) {
        Objects.requireNonNull(appId, "appId");
        if (byIdCache != null) {
            Application cached = byIdCache.getIfPresent(appId);
            if (cached != null) {
                return Optional.of(cached);
            }
        }

        Optional<Application> loaded = findById.apply(appId);
        loaded.ifPresent(this::cache);
        return loaded;
    }

    /** Resolves an application by UUID or throws {@link NotFoundException}. */
    public Application requireById(UUID appId) {
        return findById(appId)
                .orElseThrow(() -> new NotFoundException("application_not_found",
                        "Application '" + appId + "' not found"));
    }

    private void cache(Application app) {
        if (byNameCache != null) {
            byNameCache.put(cacheKey(app.orgName(), app.name()), app);
            byIdCache.put(app.id(), app);
        }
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
