package org.losergrid.core.auth;

import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The three roles every application gets, and their initial permissions.
 *
 * <ul>
 *   <li>{@code guest}: applies to every request, with or without a token. It can register a user.</li>
 *   <li>{@code default}: applies to every authenticated app user. It can read everything and
 *       change only its own user entity and the paths below it.</li>
 *   <li>{@code admin}: full access to the application.</li>
 * </ul>
 */
public final class BuiltInRoles {

    public static final String ADMIN = "admin";
    public static final String DEFAULT = "default";
    public static final String GUEST = "guest";

    public static final Set<String> NAMES = Set.of(ADMIN, DEFAULT, GUEST);

    /** Initial permissions, in a stable order, per built-in role. */
    public static final Map<String, List<String>> PERMISSIONS = Map.of(
            ADMIN, List.of("get,post,put,delete:/**"),
            DEFAULT, List.of("get:/**", "get,post,put,delete:/users/${user}/**"),
            GUEST, List.of("post:/users"));

    private BuiltInRoles() {
    }
}
