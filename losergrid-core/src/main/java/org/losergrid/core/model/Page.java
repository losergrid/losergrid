package org.losergrid.core.model;

import java.util.List;
import java.util.Objects;

/** Cursor-paginated slice of items; {@code cursor} is {@code null} when no more pages remain. */
public record Page<T>(List<T> items, String cursor) {

    public Page {
        items = List.copyOf(Objects.requireNonNull(items, "items"));
    }
}
