package org.losergrid.api.auth;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Declares who may call a REST resource method. {@link AuthFilter} enforces it.
 * A method without this annotation (on the method or its class) is restricted to the
 * system administrator, so new endpoints are closed until someone opens them.
 */
@Retention(RetentionPolicy.RUNTIME)
@Target({ElementType.TYPE, ElementType.METHOD})
public @interface Access {

    Level value();

    enum Level {
        /** Anyone, with or without a token. Token endpoints and {@code /status}. */
        PUBLIC,
        /** The system administrator only. */
        SYSADMIN,
        /** Any admin token (any org). */
        ADMIN,
        /** Organization creation: any admin, or anyone when open registration is on. */
        ORG_CREATE,
        /**
         * An admin of the organization in path parameter {@code org} (or of the app in
         * {@code id}), that organization's client, or the system administrator.
         */
        ORG_ADMIN,
        /** Application data under {@code /{org}/{app}}: path-based RBAC. */
        APP_DATA
    }
}
