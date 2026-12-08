package org.losergrid.core.auth;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.losergrid.core.exception.BadRequestException;

/**
 * One Usergrid permission: {@code operations:path[,path...]}.
 *
 * <p>Examples: {@code get:/**}, {@code get,put,post,delete:/users/${user}/**}, {@code *:/devices/*}.
 * Operations are {@code get}, {@code post}, {@code put}, {@code delete}, or {@code *} for all four.
 * A path can hold {@code ${name}} variables, which are replaced with caller values before matching.
 */
public record Permission(String text, Set<Operation> operations, List<String> paths) {

    /** HTTP operations a permission can grant. */
    public enum Operation {
        GET, POST, PUT, DELETE;

        /** Maps an HTTP method to an operation. HEAD and OPTIONS map to GET, PATCH maps to PUT. */
        public static Operation fromHttpMethod(String method) {
            return switch (method.toUpperCase(Locale.ROOT)) {
                case "GET", "HEAD", "OPTIONS" -> GET;
                case "POST" -> POST;
                case "PUT", "PATCH" -> PUT;
                case "DELETE" -> DELETE;
                default -> throw new IllegalArgumentException("Unsupported HTTP method: " + method);
            };
        }
    }

    private static final Pattern VARIABLE = Pattern.compile("\\$\\{([a-z][a-z0-9_]*)}");

    public Permission {
        Objects.requireNonNull(text, "text");
        operations = Set.copyOf(operations);
        paths = List.copyOf(paths);
    }

    /**
     * Parses and normalizes a permission string.
     *
     * @throws BadRequestException with code {@code invalid_permission} if the string is malformed
     */
    public static Permission parse(String raw) {
        if (raw == null || raw.isBlank()) {
            throw invalid(raw, "permission must not be blank");
        }
        String trimmed = raw.trim().toLowerCase(Locale.ROOT);
        int colon = trimmed.indexOf(':');
        if (colon <= 0 || colon == trimmed.length() - 1) {
            throw invalid(raw, "expected 'operations:path'");
        }

        EnumSet<Operation> ops = EnumSet.noneOf(Operation.class);
        for (String op : trimmed.substring(0, colon).split(",")) {
            String o = op.trim();
            switch (o) {
                case "*" -> ops.addAll(EnumSet.allOf(Operation.class));
                case "get" -> ops.add(Operation.GET);
                case "post" -> ops.add(Operation.POST);
                case "put" -> ops.add(Operation.PUT);
                case "delete" -> ops.add(Operation.DELETE);
                default -> throw invalid(raw, "unknown operation '" + o + "'");
            }
        }

        List<String> paths = new ArrayList<>();
        for (String p : trimmed.substring(colon + 1).split(",")) {
            String path = p.trim();
            if (!path.startsWith("/")) {
                throw invalid(raw, "path '" + path + "' must start with '/'");
            }
            if (path.contains("..") || VARIABLE.matcher(path).replaceAll("").contains("$")) {
                throw invalid(raw, "path '" + path + "' is not allowed");
            }
            paths.add(path);
        }

        List<String> opNames = new ArrayList<>();
        for (Operation op : Operation.values()) {
            if (ops.contains(op)) {
                opNames.add(op.name().toLowerCase(Locale.ROOT));
            }
        }
        String normalized = String.join(",", opNames) + ":" + String.join(",", paths);
        return new Permission(normalized, ops, paths);
    }

    /**
     * Returns true if this permission grants {@code op} on {@code path}.
     *
     * @param variables values for {@code ${name}} variables; a variable can have several values
     *                  (for example a user's UUID and username). A path whose variable has no value
     *                  never matches.
     */
    public boolean allows(Operation op, String path, Map<String, List<String>> variables) {
        if (!operations.contains(op)) {
            return false;
        }
        for (String template : paths) {
            for (String expanded : expand(template, variables)) {
                if (PathPattern.compile(expanded).matches(path)) {
                    return true;
                }
            }
        }
        return false;
    }

    /** Expands every {@code ${name}} in {@code template} with each combination of values. */
    static List<String> expand(String template, Map<String, List<String>> variables) {
        Matcher m = VARIABLE.matcher(template);
        if (!m.find()) {
            return List.of(template);
        }
        String name = m.group(1);
        List<String> values = variables == null ? null : variables.get(name);
        if (values == null || values.isEmpty()) {
            return List.of();
        }
        List<String> out = new ArrayList<>();
        for (String value : values) {
            if (value == null || value.isBlank() || value.contains("/") || value.contains("*")) {
                continue;
            }
            String replaced = template.substring(0, m.start())
                    + value.toLowerCase(Locale.ROOT)
                    + template.substring(m.end());
            out.addAll(expand(replaced, variables));
        }
        return out;
    }

    private static BadRequestException invalid(String raw, String reason) {
        return new BadRequestException("invalid_permission",
                "Invalid permission '" + raw + "': " + reason);
    }

    @Override
    public String toString() {
        return text;
    }
}
