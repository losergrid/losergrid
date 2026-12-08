package org.losergrid.ql.ast;

import java.util.Objects;

public record QlSort(String property, Direction direction) {

    public enum Direction {
        ASC,
        DESC
    }

    public QlSort {
        Objects.requireNonNull(property, "property");
        Objects.requireNonNull(direction, "direction");
    }
}
