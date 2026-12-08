package org.losergrid.api.auth;

import jakarta.enterprise.context.RequestScoped;

/** Holds the {@link Principal} that {@link AuthFilter} resolved for the current request. */
@RequestScoped
public class RequestAuth {

    private Principal principal = Principal.ANONYMOUS;

    public Principal principal() {
        return principal;
    }

    void set(Principal principal) {
        this.principal = principal;
    }
}
