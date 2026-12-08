package org.losergrid.api.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import jakarta.ws.rs.core.MultivaluedHashMap;
import jakarta.ws.rs.core.MultivaluedMap;
import jakarta.ws.rs.core.PathSegment;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.losergrid.core.exception.BadRequestException;

class AuthFilterTest {

    @Test
    void rbacMutationsNeedTheAdminRole() {
        assertThat(AuthFilter.isRbacMutation("POST", List.of("roles"))).isTrue();
        assertThat(AuthFilter.isRbacMutation("POST", List.of("roles", "editor", "permissions"))).isTrue();
        assertThat(AuthFilter.isRbacMutation("DELETE", List.of("roles", "editor"))).isTrue();
        assertThat(AuthFilter.isRbacMutation("POST", List.of("users", "dave", "roles", "admin"))).isTrue();
        assertThat(AuthFilter.isRbacMutation("POST", List.of("users", "dave", "roles", "roles", "admin"))).isTrue();
        assertThat(AuthFilter.isRbacMutation("POST", List.of("users", "dave", "permissions"))).isTrue();
        assertThat(AuthFilter.isRbacMutation("POST", List.of("users", "dave", "groups", "staff"))).isTrue();
        assertThat(AuthFilter.isRbacMutation("POST", List.of("groups", "staff", "users", "dave"))).isTrue();

        assertThat(AuthFilter.isRbacMutation("GET", List.of("roles", "editor", "permissions"))).isFalse();
        assertThat(AuthFilter.isRbacMutation("PUT", List.of("users", "dave"))).isFalse();
        assertThat(AuthFilter.isRbacMutation("POST", List.of("users", "dave", "likes", "posts", "p1"))).isFalse();
        assertThat(AuthFilter.isRbacMutation("POST", List.of("groups"))).isFalse();
        assertThat(AuthFilter.isRbacMutation("POST", List.of())).isFalse();
    }

    @Test
    void relativeSegmentsDropOrgAndAppAndRejectTraversal() {
        assertThat(AuthFilter.relativeSegments(segments("acme", "eats", "Users", "Dave")))
                .containsExactly("users", "dave");
        assertThat(AuthFilter.relativeSegments(segments("acme", "eats", "users", "", "dave")))
                .containsExactly("users", "dave");
        for (String bad : List.of("..", ".", "dave/../alex", "a\\b")) {
            assertThatThrownBy(() -> AuthFilter.relativeSegments(segments("acme", "eats", "users", bad)))
                    .as(bad)
                    .isInstanceOf(BadRequestException.class);
        }
    }

    private static List<PathSegment> segments(String... parts) {
        return Arrays.stream(parts).map(AuthFilterTest::segment).toList();
    }

    private static PathSegment segment(String path) {
        return new PathSegment() {
            @Override
            public String getPath() {
                return path;
            }

            @Override
            public MultivaluedMap<String, String> getMatrixParameters() {
                return new MultivaluedHashMap<>();
            }
        };
    }
}
