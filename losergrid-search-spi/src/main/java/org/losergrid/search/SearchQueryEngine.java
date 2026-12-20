package org.losergrid.search;

import org.losergrid.ql.QueryScope;
import org.losergrid.ql.ast.QlQuery;

/** Read-side SPI implemented by each search backend to execute parsed Usergrid {@code ql} ASTs. */
public interface SearchQueryEngine {

    /**
     * Executes a parsed {@link QlQuery} within {@code scope} and returns entity references for
     * Cassandra hydration plus an optional cursor for the next page.
     */
    SearchPage execute(QlQuery ast, QueryScope scope, int limit, String cursor);

    /**
     * Probes whether at least one result exists at {@code cursor}. Called only when
     * {@link SearchPage#cursorVerified()} is {@code false}.
     */
    default boolean hasMore(QlQuery ast, QueryScope scope, String cursor) {
        return !execute(ast, scope, 1, cursor).hits().isEmpty();
    }
}
