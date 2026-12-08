package org.losergrid.api.entity;

import jakarta.ws.rs.container.ContainerRequestContext;
import java.net.URI;
import java.util.Map;
import java.util.Set;
import org.jboss.resteasy.reactive.server.ServerRequestFilter;

/**
 * Usergrid accepts the singular name of its built-in collections, and its SDKs use it: they
 * post a user to {@code /{org}/{app}/user}. This pre-matching filter rewrites that path
 * segment to the plural, so routing, RBAC path matching and response paths all see
 * {@code /users}. Other collections are not touched.
 */
public class CollectionAliasFilter {

    static final Map<String, String> ALIASES = Map.of(
            "user", "users",
            "group", "groups",
            "role", "roles",
            "activity", "activities");

    /** Root path segments that are not organizations. */
    private static final Set<String> NOT_AN_ORG = Set.of("management", "portal", "q", "status");

    @ServerRequestFilter(preMatching = true)
    public void rewrite(ContainerRequestContext ctx) {
        URI uri = ctx.getUriInfo().getRequestUri();
        String rewritten = rewritePath(uri.getRawPath());
        if (rewritten == null) {
            return;
        }
        ctx.setRequestUri(URI.create(uri.getScheme() + "://" + uri.getRawAuthority() + rewritten
                + (uri.getRawQuery() == null ? "" : "?" + uri.getRawQuery())));
    }

    /** Returns the path with its collection segment pluralized, or null when nothing changes. */
    static String rewritePath(String rawPath) {
        if (rawPath == null || !rawPath.startsWith("/")) {
            return null;
        }
        String[] parts = rawPath.split("/", 5);   // "", org, app, collection, rest
        if (parts.length < 4 || NOT_AN_ORG.contains(parts[1])) {
            return null;
        }
        String plural = ALIASES.get(parts[3].toLowerCase(java.util.Locale.ROOT));
        if (plural == null) {
            return null;
        }
        parts[3] = plural;
        return String.join("/", parts);
    }
}
