package org.losergrid.core.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.losergrid.core.auth.Permission.Operation;
import org.losergrid.core.exception.BadRequestException;

class PermissionTest {

    private static final Map<String, List<String>> DAVE = Map.of(
            "user", List.of("6b1f7e30-4b22-11f1-8a11-0242ac120002", "dave"));

    @Test
    void parsesAndNormalizes() {
        Permission p = Permission.parse(" DELETE,get , PUT:/Users/${user}/** ");
        assertThat(p.operations()).containsExactlyInAnyOrder(Operation.GET, Operation.PUT, Operation.DELETE);
        assertThat(p.paths()).containsExactly("/users/${user}/**");
        assertThat(p.text()).isEqualTo("get,put,delete:/users/${user}/**");
    }

    @Test
    void starMeansAllOperations() {
        Permission p = Permission.parse("*:/devices/*");
        assertThat(p.operations()).containsExactlyInAnyOrder(Operation.values());
        assertThat(p.text()).isEqualTo("get,post,put,delete:/devices/*");
    }

    @Test
    void multiplePaths() {
        Permission p = Permission.parse("get:/users,/groups/*");
        assertThat(p.allows(Operation.GET, "/users", Map.of())).isTrue();
        assertThat(p.allows(Operation.GET, "/groups/admins", Map.of())).isTrue();
        assertThat(p.allows(Operation.GET, "/roles", Map.of())).isFalse();
    }

    @Test
    void rejectsMalformed() {
        for (String bad : List.of("", "get", "get:", ":/users", "fetch:/users", "get:users",
                "get:/users/../roles", "get:/users/$x", "get:/a/${user}/$b")) {
            assertThatThrownBy(() -> Permission.parse(bad))
                    .as(bad)
                    .isInstanceOf(BadRequestException.class)
                    .extracting("errorCode").isEqualTo("invalid_permission");
        }
    }

    @Test
    void userTemplateMatchesUuidOrUsername() {
        Permission p = Permission.parse("get,put,post,delete:/users/${user}/**");
        assertThat(p.allows(Operation.PUT, "/users/dave", DAVE)).isTrue();
        assertThat(p.allows(Operation.PUT, "/users/DAVE", DAVE)).isTrue();
        assertThat(p.allows(Operation.PUT, "/users/6b1f7e30-4b22-11f1-8a11-0242ac120002", DAVE)).isTrue();
        assertThat(p.allows(Operation.POST, "/users/dave/likes/posts/p1", DAVE)).isTrue();
        assertThat(p.allows(Operation.PUT, "/users/alex", DAVE)).isFalse();
        assertThat(p.allows(Operation.PUT, "/users/dave2", DAVE)).isFalse();
        assertThat(p.allows(Operation.PUT, "/users", DAVE)).isFalse();
    }

    @Test
    void templateWithoutValueNeverMatches() {
        Permission p = Permission.parse("put:/users/${user}/**");
        assertThat(p.allows(Operation.PUT, "/users/dave", Map.of())).isFalse();
        assertThat(p.allows(Operation.PUT, "/users/${user}", Map.of())).isFalse();
    }

    @Test
    void templateValuesCannotInjectWildcardsOrSegments() {
        Permission p = Permission.parse("put:/users/${user}");
        assertThat(p.allows(Operation.PUT, "/users/alex",
                Map.of("user", List.of("*")))).isFalse();
        assertThat(p.allows(Operation.PUT, "/users/a/b",
                Map.of("user", List.of("a/b")))).isFalse();
    }

    @Test
    void operationMapping() {
        assertThat(Operation.fromHttpMethod("head")).isEqualTo(Operation.GET);
        assertThat(Operation.fromHttpMethod("PATCH")).isEqualTo(Operation.PUT);
        assertThatThrownBy(() -> Operation.fromHttpMethod("TRACE"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void permissionSetUnionsGrants() {
        PermissionSet set = PermissionSet.of(List.of(
                "get:/**", "get,put,post,delete:/users/${user}/**", "post:/users", "garbage"));
        assertThat(set.permissions()).hasSize(3);
        assertThat(set.allows("GET", "/restaurants/thai", DAVE)).isTrue();
        assertThat(set.allows("POST", "/users", DAVE)).isTrue();
        assertThat(set.allows("PUT", "/users/dave", DAVE)).isTrue();
        assertThat(set.allows("PUT", "/users/alex", DAVE)).isFalse();
        assertThat(set.allows("DELETE", "/restaurants/thai", DAVE)).isFalse();
    }

    @Test
    void builtInGuestRoleOnlyAllowsRegistration() {
        PermissionSet guest = PermissionSet.of(BuiltInRoles.PERMISSIONS.get(BuiltInRoles.GUEST));
        assertThat(guest.allows("POST", "/users", Map.of())).isTrue();
        assertThat(guest.allows("GET", "/users", Map.of())).isFalse();
        assertThat(guest.allows("GET", "/restaurants", Map.of())).isFalse();
        assertThat(guest.allows("PUT", "/users/dave", Map.of())).isFalse();
    }

    @Test
    void builtInPermissionsParse() {
        BuiltInRoles.PERMISSIONS.values().forEach(list -> list.forEach(Permission::parse));
        assertThat(BuiltInRoles.PERMISSIONS.keySet()).containsExactlyInAnyOrderElementsOf(BuiltInRoles.NAMES);
    }
}
