package org.losergrid.core.model;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/** Tenant application belonging to an {@link Organization}. */
public record Application(UUID id, String orgName, String name, Instant createdAt) {

    public Application {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(orgName, "orgName");
        Objects.requireNonNull(name, "name");
        Objects.requireNonNull(createdAt, "createdAt");
    }
}
