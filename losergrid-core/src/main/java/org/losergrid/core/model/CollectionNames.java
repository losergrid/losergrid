package org.losergrid.core.model;

import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;
import org.losergrid.core.exception.BadRequestException;

/**
 * Naming rules, singularization, and unique-key definitions for Usergrid tenants and collections.
 */
public final class CollectionNames {

    private static final Pattern TENANT_SLUG_PATTERN = Pattern.compile("^[a-z0-9][a-z0-9._-]{0,63}$");
    private static final Pattern COLLECTION_PATTERN = Pattern.compile("^[a-z][a-z0-9_-]{0,63}$");
    private static final Set<String> RESERVED_ORG_NAMES = Set.of("management", "portal", "q", "status");

    private CollectionNames() {
    }

    /** Normalizes and validates an organization name, rejecting reserved root path prefixes. */
    public static String normalizeOrgName(String raw) {
        String normalized = normalizeTenantSlug(raw, "organization");
        if (RESERVED_ORG_NAMES.contains(normalized)) {
            throw new BadRequestException("invalid_name",
                    "Organization name '" + normalized + "' is reserved");
        }
        return normalized;
    }

    /** Normalizes and validates an organization or application slug. */
    public static String normalizeTenantSlug(String raw, String fieldName) {
        if (raw == null || raw.isBlank()) {
            throw new BadRequestException("invalid_name", fieldName + " must not be blank");
        }
        String normalized = raw.trim().toLowerCase(Locale.ROOT);
        if (!TENANT_SLUG_PATTERN.matcher(normalized).matches()) {
            throw new BadRequestException("invalid_name",
                    fieldName + " '" + raw + "' must match " + TENANT_SLUG_PATTERN.pattern());
        }
        return normalized;
    }

    /** Normalizes and validates a collection name. */
    public static String normalizeCollection(String raw) {
        return normalizeIdentifier(raw, "collection", "invalid_collection");
    }

    /** Normalizes and validates a graph edge verb, rejecting {@code connecting}. */
    public static String normalizeVerb(String raw) {
        String normalized = normalizeIdentifier(raw, "verb", "invalid_verb");
        if ("connecting".equals(normalized)) {
            throw new BadRequestException("invalid_verb", "Edge verb 'connecting' is reserved");
        }
        return normalized;
    }

    private static String normalizeIdentifier(String raw, String label, String errorCode) {
        if (raw == null || raw.isBlank()) {
            throw new BadRequestException(errorCode, label + " must not be blank");
        }
        String normalized = raw.trim().toLowerCase(Locale.ROOT);
        if (!COLLECTION_PATTERN.matcher(normalized).matches()) {
            throw new BadRequestException(errorCode,
                    label + " '" + raw + "' must match " + COLLECTION_PATTERN.pattern());
        }
        return normalized;
    }

    /**
     * Pragmatic singularization of a collection name for the entity {@code type} field.
     */
    public static String singularize(String collection) {
        String normalized = normalizeCollection(collection);
        if (normalized.endsWith("ies") && normalized.length() > 3) {
            return normalized.substring(0, normalized.length() - 3) + "y";
        }
        if (normalized.endsWith("ches") || normalized.endsWith("shes")
                || normalized.endsWith("xes") || normalized.endsWith("zes")
                || normalized.endsWith("ses")) {
            return normalized.substring(0, normalized.length() - 2);
        }
        if (normalized.endsWith("s")
                && !normalized.endsWith("ss")
                && !normalized.endsWith("us")
                && !normalized.endsWith("is")
                && normalized.length() > 1) {
            return normalized.substring(0, normalized.length() - 1);
        }
        return normalized;
    }

    /**
     * Ordered list of unique property keys enforced via Cassandra LWT for a collection.
     */
    public static List<String> uniqueKeysFor(String collection) {
        String normalized = normalizeCollection(collection);
        return switch (normalized) {
            case "users" -> List.of("username", "email");
            case "groups" -> List.of("path");
            default -> List.of("name");
        };
    }
}
