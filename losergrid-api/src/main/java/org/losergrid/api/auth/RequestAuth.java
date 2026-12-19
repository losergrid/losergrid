package org.losergrid.api.auth;

import jakarta.enterprise.context.RequestScoped;
import org.losergrid.core.model.Application;

/**
 * Holds the {@link Principal} and resolved {@link Application} that {@link AuthFilter} (or
 * {@link ApplicationResolver}) resolved for the current request.
 */
@RequestScoped
public class RequestAuth {

    private Principal principal = Principal.ANONYMOUS;
    private Application application;

    public Principal principal() {
        return principal;
    }

    void set(Principal principal) {
        this.principal = principal;
    }

    public Application application() {
        return application;
    }

    void setApplication(Application application) {
        this.application = application;
    }
}
