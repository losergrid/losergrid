package org.losergrid.api.entity;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class EntityResourceTest {

    @Test
    void binaryOnlyWhenAcceptExcludesJson() {
        assertThat(EntityResource.wantsBinary(null)).isFalse();
        assertThat(EntityResource.wantsBinary("")).isFalse();
        assertThat(EntityResource.wantsBinary("*/*")).isFalse();
        assertThat(EntityResource.wantsBinary("application/json")).isFalse();
        assertThat(EntityResource.wantsBinary("application/json; charset=utf-8")).isFalse();
        assertThat(EntityResource.wantsBinary("text/html,application/xhtml+xml,*/*;q=0.8")).isFalse();
        assertThat(EntityResource.wantsBinary("application/vnd.api+json")).isFalse();
        assertThat(EntityResource.wantsBinary("image/png")).isTrue();
        assertThat(EntityResource.wantsBinary("image/*")).isTrue();
        assertThat(EntityResource.wantsBinary("application/pdf, image/png;q=0.5")).isTrue();
        assertThat(EntityResource.wantsBinary("application/octet-stream")).isTrue();
    }

    @Test
    void membershipPairs() {
        assertThat(EntityResource.Membership.of("groups", "users")).get()
                .extracting(EntityResource.Membership::targetCollection).isEqualTo("users");
        assertThat(EntityResource.Membership.of("users", "roles")).get()
                .extracting(EntityResource.Membership::targetCollection).isEqualTo("roles");
        assertThat(EntityResource.Membership.of("users", "likes")).isEmpty();
        assertThat(EntityResource.Membership.of("restaurants", "users")).isEmpty();
    }
}
