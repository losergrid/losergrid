package org.losergrid.search;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/** Readiness status reported by a {@link SearchBackend}. */
public record SearchHealth(boolean up, String backend, Map<String, String> details) {

    public SearchHealth {
        Objects.requireNonNull(backend, "backend");
        details = details == null
                ? Map.of()
                : Collections.unmodifiableMap(new LinkedHashMap<>(details));
    }

    public static SearchHealth up(String backend, Map<String, String> details) {
        return new SearchHealth(true, backend, details);
    }

    public static SearchHealth down(String backend, Map<String, String> details) {
        return new SearchHealth(false, backend, details);
    }
}
