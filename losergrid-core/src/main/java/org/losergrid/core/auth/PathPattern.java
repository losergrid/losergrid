package org.losergrid.core.auth;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

/**
 * Ant-style path pattern used by Usergrid permissions.
 *
 * <ul>
 *   <li>{@code *} matches exactly one path segment (or part of one, as in {@code dev*}).</li>
 *   <li>{@code **} matches zero or more segments, so {@code /users/dave/**} matches {@code /users/dave}.</li>
 *   <li>Matching ignores case, empty segments and a trailing slash.</li>
 * </ul>
 */
public final class PathPattern {

    private final String pattern;
    private final List<String> segments;

    private PathPattern(String pattern, List<String> segments) {
        this.pattern = pattern;
        this.segments = segments;
    }

    /** Compiles a pattern that must start with {@code /}. */
    public static PathPattern compile(String pattern) {
        Objects.requireNonNull(pattern, "pattern");
        String trimmed = pattern.trim().toLowerCase(Locale.ROOT);
        if (!trimmed.startsWith("/")) {
            throw new IllegalArgumentException("Permission path must start with '/': " + pattern);
        }
        return new PathPattern(trimmed, split(trimmed));
    }

    /** Returns the normalized pattern text. */
    public String pattern() {
        return pattern;
    }

    /** Returns true if {@code path} matches this pattern. */
    public boolean matches(String path) {
        Objects.requireNonNull(path, "path");
        List<String> target = split(path.toLowerCase(Locale.ROOT));
        return match(0, target, 0, new Boolean[segments.size() + 1][target.size() + 1]);
    }

    private boolean match(int p, List<String> target, int t, Boolean[][] memo) {
        if (memo[p][t] != null) {
            return memo[p][t];
        }
        boolean result;
        if (p == segments.size()) {
            result = t == target.size();
        } else {
            String seg = segments.get(p);
            if ("**".equals(seg)) {
                // Consume zero segments, or one segment and stay on '**'.
                result = match(p + 1, target, t, memo)
                        || (t < target.size() && match(p, target, t + 1, memo));
            } else {
                result = t < target.size()
                        && segmentMatches(seg, target.get(t))
                        && match(p + 1, target, t + 1, memo);
            }
        }
        memo[p][t] = result;
        return result;
    }

    /** Glob match of one segment where {@code *} matches any run of characters. */
    static boolean segmentMatches(String glob, String value) {
        if ("*".equals(glob)) {
            return !value.isEmpty();
        }
        if (glob.indexOf('*') < 0) {
            return glob.equals(value);
        }
        int g = 0;
        int v = 0;
        int star = -1;
        int mark = 0;
        while (v < value.length()) {
            if (g < glob.length() && glob.charAt(g) == value.charAt(v)) {
                g++;
                v++;
            } else if (g < glob.length() && glob.charAt(g) == '*') {
                star = g++;
                mark = v;
            } else if (star >= 0) {
                g = star + 1;
                v = ++mark;
            } else {
                return false;
            }
        }
        while (g < glob.length() && glob.charAt(g) == '*') {
            g++;
        }
        return g == glob.length();
    }

    private static List<String> split(String path) {
        List<String> out = new ArrayList<>();
        for (String part : path.split("/")) {
            if (!part.isEmpty()) {
                out.add(part);
            }
        }
        return out;
    }

    @Override
    public String toString() {
        return pattern;
    }
}
