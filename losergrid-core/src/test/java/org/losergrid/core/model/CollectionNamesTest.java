package org.losergrid.core.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;
import org.losergrid.core.exception.BadRequestException;

class CollectionNamesTest {

    @Test
    void normalizesValidOrgAndAppSlugs() {
        assertThat(CollectionNames.normalizeOrgName("  SnoopDave.LLC  ")).isEqualTo("snoopdave.llc");
        assertThat(CollectionNames.normalizeTenantSlug("my-app_1", "application")).isEqualTo("my-app_1");
    }

    @Test
    void rejectsReservedAndMalformedOrgNames() {
        assertThatThrownBy(() -> CollectionNames.normalizeOrgName("management"))
                .isInstanceOf(BadRequestException.class);
        assertThatThrownBy(() -> CollectionNames.normalizeOrgName("q"))
                .isInstanceOf(BadRequestException.class);
        assertThatThrownBy(() -> CollectionNames.normalizeOrgName("status"))
                .isInstanceOf(BadRequestException.class);
        assertThatThrownBy(() -> CollectionNames.normalizeOrgName("-bad"))
                .isInstanceOf(BadRequestException.class);
        assertThatThrownBy(() -> CollectionNames.normalizeOrgName("  "))
                .isInstanceOf(BadRequestException.class);
    }

    @Test
    void singularizesCollections() {
        assertThat(CollectionNames.singularize("restaurants")).isEqualTo("restaurant");
        assertThat(CollectionNames.singularize("users")).isEqualTo("user");
        assertThat(CollectionNames.singularize("activities")).isEqualTo("activity");
        assertThat(CollectionNames.singularize("boxes")).isEqualTo("box");
        assertThat(CollectionNames.singularize("status")).isEqualTo("status");
    }

    @Test
    void resolvesUniqueKeysPerCollection() {
        assertThat(CollectionNames.uniqueKeysFor("users")).containsExactly("username", "email");
        assertThat(CollectionNames.uniqueKeysFor("groups")).containsExactly("path");
        assertThat(CollectionNames.uniqueKeysFor("roles")).containsExactly("name");
        assertThat(CollectionNames.uniqueKeysFor("restaurants")).containsExactly("name");
    }

    @Test
    void normalizesVerbsAndRejectsReservedOrMalformed() {
        assertThat(CollectionNames.normalizeVerb("  Following  ")).isEqualTo("following");
        assertThat(CollectionNames.normalizeVerb("member_of-2")).isEqualTo("member_of-2");

        assertThatThrownBy(() -> CollectionNames.normalizeVerb("connecting"))
                .isInstanceOf(BadRequestException.class);
        assertThatThrownBy(() -> CollectionNames.normalizeVerb("CONNECTING"))
                .isInstanceOf(BadRequestException.class);
        assertThatThrownBy(() -> CollectionNames.normalizeVerb(" "))
                .isInstanceOf(BadRequestException.class);
        assertThatThrownBy(() -> CollectionNames.normalizeVerb("1bad"))
                .isInstanceOf(BadRequestException.class);
    }
}
