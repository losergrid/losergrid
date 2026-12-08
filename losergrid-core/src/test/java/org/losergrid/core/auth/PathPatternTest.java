package org.losergrid.core.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class PathPatternTest {

    @ParameterizedTest(name = "{0} vs {1} -> {2}")
    @CsvSource({
            "/users, /users, true",
            "/users, /users/, true",
            "/users, /Users, true",
            "/users, /users/dave, false",
            "/users/*, /users/dave, true",
            "/users/*, /users, false",
            "/users/*, /users/dave/likes, false",
            "/users/**, /users, true",
            "/users/**, /users/dave, true",
            "/users/**, /users/dave/likes/posts/p1, true",
            "/users/**, /groups/dave, false",
            "/**, /, true",
            "/**, /anything/at/all, true",
            "/users/*/likes, /users/dave/likes, true",
            "/users/*/likes, /users/dave/follows, false",
            "/users/**/likes, /users/likes, true",
            "/users/**/likes, /users/a/b/c/likes, true",
            "/users/**/likes, /users/a/b/c/likes/x, false",
            "/devices/dev*, /devices/device1, true",
            "/devices/dev*, /devices/dev, true",
            "/devices/dev*, /devices/phone, false",
            "/devices/*1, /devices/device1, true",
            "/devices/d*e*1, /devices/device1, true",
            "/users//dave, /users/dave, true",
    })
    void matches(String pattern, String path, boolean expected) {
        assertThat(PathPattern.compile(pattern).matches(path)).isEqualTo(expected);
    }

    @Test
    void rejectsRelativePattern() {
        assertThatThrownBy(() -> PathPattern.compile("users/*"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void segmentGlob() {
        assertThat(PathPattern.segmentMatches("*", "")).isFalse();
        assertThat(PathPattern.segmentMatches("a*", "a")).isTrue();
        assertThat(PathPattern.segmentMatches("*b", "ab")).isTrue();
        assertThat(PathPattern.segmentMatches("*b", "ba")).isFalse();
    }
}
