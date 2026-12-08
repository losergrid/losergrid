package org.losergrid.ql.ast;

import java.util.List;
import java.util.Objects;

/** Parsed Usergrid {@code ql} query. Empty {@code selectFields} means {@code *}. */
public record QlQuery(List<String> selectFields, QlExpr where, List<QlSort> orderBy) {

    public QlQuery {
        selectFields = selectFields == null ? List.of() : List.copyOf(selectFields);
        orderBy = orderBy == null ? List.of() : List.copyOf(orderBy);
        Objects.requireNonNull(selectFields, "selectFields");
        Objects.requireNonNull(orderBy, "orderBy");
    }
}
