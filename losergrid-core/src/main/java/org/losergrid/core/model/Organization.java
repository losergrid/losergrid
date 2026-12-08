package org.losergrid.core.model;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/** Top-level tenant organization. */
public record Organization(UUID id, String name, Instant createdAt) {

    public Organization {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(name, "name");
        Objects.requireNonNull(createdAt, "createdAt");
    }
}
