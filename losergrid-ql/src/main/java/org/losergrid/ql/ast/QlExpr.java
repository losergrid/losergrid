package org.losergrid.ql.ast;

import java.util.Objects;

public sealed interface QlExpr
        permits QlExpr.And, QlExpr.Or, QlExpr.Not, QlExpr.Comparison, QlExpr.Contains, QlExpr.Within {

    record And(QlExpr left, QlExpr right) implements QlExpr {
        public And {
            Objects.requireNonNull(left, "left");
            Objects.requireNonNull(right, "right");
        }
    }

    record Or(QlExpr left, QlExpr right) implements QlExpr {
        public Or {
            Objects.requireNonNull(left, "left");
            Objects.requireNonNull(right, "right");
        }
    }

    record Not(QlExpr expr) implements QlExpr {
        public Not {
            Objects.requireNonNull(expr, "expr");
        }
    }

    record Comparison(String property, ComparisonOp op, QlValue value) implements QlExpr {
        public Comparison {
            Objects.requireNonNull(property, "property");
            Objects.requireNonNull(op, "op");
            Objects.requireNonNull(value, "value");
        }
    }

    record Contains(String property, String pattern) implements QlExpr {
        public Contains {
            Objects.requireNonNull(property, "property");
            Objects.requireNonNull(pattern, "pattern");
        }
    }

    record Within(String property, double distanceMeters, double latitude, double longitude) implements QlExpr {
        public Within {
            Objects.requireNonNull(property, "property");
        }
    }
}
