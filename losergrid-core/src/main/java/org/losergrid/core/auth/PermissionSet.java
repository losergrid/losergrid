package org.losergrid.core.auth;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The effective permissions of one caller: the union of its roles, group roles and direct grants.
 * Permissions only grant; there are no deny rules.
 */
public final class PermissionSet {

    private final List<Permission> permissions;

    private PermissionSet(List<Permission> permissions) {
        this.permissions = List.copyOf(permissions);
    }

    /** Parses each string. Invalid entries are skipped so one bad grant cannot block a request. */
    public static PermissionSet of(Collection<String> raw) {
        Set<String> seen = new LinkedHashSet<>();
        List<Permission> parsed = new ArrayList<>();
        for (String s : raw) {
            try {
                Permission p = Permission.parse(s);
                if (seen.add(p.text())) {
                    parsed.add(p);
                }
            } catch (RuntimeException ignored) {
                // Stored permissions are validated on write; ignore legacy or corrupt entries.
            }
        }
        return new PermissionSet(parsed);
    }

    public List<Permission> permissions() {
        return permissions;
    }

    /** Returns true if any permission grants the HTTP {@code method} on {@code path}. */
    public boolean allows(String method, String path, Map<String, List<String>> variables) {
        Permission.Operation op = Permission.Operation.fromHttpMethod(method);
        for (Permission p : permissions) {
            if (p.allows(op, path, variables)) {
                return true;
            }
        }
        return false;
    }
}
