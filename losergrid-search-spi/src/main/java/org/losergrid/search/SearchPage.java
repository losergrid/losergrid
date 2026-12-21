package org.losergrid.search;

import java.util.List;
import java.util.Objects;

/**
 * Page of entity references returned by {@link SearchQueryEngine#execute}.
 *
 * <p>When {@code cursorVerified} is {@code false} and {@code nextCursor} is non-null, the caller
 * should invoke {@link SearchQueryEngine#hasMore} to avoid exposing a cursor to an empty final page.
 */
public record SearchPage(List<EntityRef> hits, String nextCursor, boolean cursorVerified) {

    public SearchPage {
        Objects.requireNonNull(hits, "hits");
        hits = List.copyOf(hits);
    }

    public static SearchPage verified(List<EntityRef> hits, String nextCursor) {
        return new SearchPage(hits, nextCursor, true);
    }

    public static SearchPage unverified(List<EntityRef> hits, String candidateCursor) {
        return new SearchPage(hits, candidateCursor, false);
    }
}
