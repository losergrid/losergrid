package org.losergrid.api.portal;

import io.vertx.ext.web.Router;
import io.vertx.ext.web.RoutingContext;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.event.Observes;

/**
 * Sends browser page loads of Admin Portal deep links ({@code /portal/acme/eats/data}) to the
 * portal's index page, where the client-side router takes over.
 *
 * <p>This runs before the REST layer, whose {@code /{org}/{app}/...} templates would otherwise
 * take {@code portal} for an organization name ({@code portal} is also a reserved org name).
 * Only {@code GET} requests that accept HTML and whose last segment has no file extension are
 * rerouted, so assets and Vite's dev-mode module requests still reach Quinoa.
 */
@ApplicationScoped
public class PortalRoutes {

    static final String ROOT = "/portal/";

    void register(@Observes Router router) {
        // "/portal" without the trailing slash is what people type.
        router.getWithRegex("/portal").order(-1000).handler(ctx -> ctx.redirect(ROOT));
        router.get(ROOT + "*").order(-1000).handler(PortalRoutes::handle);
    }

    static void handle(RoutingContext ctx) {
        if (isPageLoad(ctx.normalizedPath(), ctx.request().getHeader("Accept"))) {
            ctx.reroute(ROOT);
        } else {
            ctx.next();
        }
    }

    static boolean isPageLoad(String path, String accept) {
        if (path == null || !path.startsWith(ROOT) || path.equals(ROOT)) {
            return false;
        }
        if (accept == null || !accept.contains("text/html")) {
            return false;
        }
        String last = path.substring(path.lastIndexOf('/') + 1);
        return !last.contains(".");
    }
}
