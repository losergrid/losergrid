package org.losergrid.ql;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.losergrid.core.exception.BadRequestException;
import org.losergrid.ql.ast.ComparisonOp;
import org.losergrid.ql.ast.QlExpr;
import org.losergrid.ql.ast.QlQuery;
import org.losergrid.ql.ast.QlSort;
import org.losergrid.ql.ast.QlValue;
import org.losergrid.ql.grammar.UsergridQLBaseVisitor;
import org.losergrid.ql.grammar.UsergridQLParser;

/**
 * Converts an ANTLR4 {@link UsergridQLParser.QueryContext} parse tree into a typed {@link QlQuery}.
 */
public final class QlAstBuilder extends UsergridQLBaseVisitor<Object> {

    public QlQuery build(UsergridQLParser.QueryContext ctx) {
        List<String> selectFields = List.of();
        if (ctx.selectClause() != null && ctx.selectClause().STAR() == null) {
            List<String> fields = new ArrayList<>(ctx.selectClause().property().size());
            for (UsergridQLParser.PropertyContext p : ctx.selectClause().property()) {
                fields.add(p.getText());
            }
            selectFields = List.copyOf(fields);
        }

        QlExpr where = ctx.expression() != null ? (QlExpr) visit(ctx.expression()) : null;

        List<QlSort> orderBy = List.of();
        if (ctx.orderByClause() != null) {
            List<QlSort> sorts = new ArrayList<>(ctx.orderByClause().sortSpec().size());
            for (UsergridQLParser.SortSpecContext spec : ctx.orderByClause().sortSpec()) {
                QlSort.Direction dir = spec.DESC() != null
                        ? QlSort.Direction.DESC
                        : QlSort.Direction.ASC;
                sorts.add(new QlSort(spec.property().getText(), dir));
            }
            orderBy = List.copyOf(sorts);
        }

        return new QlQuery(selectFields, where, orderBy);
    }

    @Override
    public QlExpr visitParenExpr(UsergridQLParser.ParenExprContext ctx) {
        return (QlExpr) visit(ctx.expression());
    }

    @Override
    public QlExpr visitNotExpr(UsergridQLParser.NotExprContext ctx) {
        return new QlExpr.Not((QlExpr) visit(ctx.expression()));
    }

    @Override
    public QlExpr visitAndExpr(UsergridQLParser.AndExprContext ctx) {
        return new QlExpr.And((QlExpr) visit(ctx.expression(0)), (QlExpr) visit(ctx.expression(1)));
    }

    @Override
    public QlExpr visitOrExpr(UsergridQLParser.OrExprContext ctx) {
        return new QlExpr.Or((QlExpr) visit(ctx.expression(0)), (QlExpr) visit(ctx.expression(1)));
    }

    @Override
    public QlExpr visitPredicateExpr(UsergridQLParser.PredicateExprContext ctx) {
        return (QlExpr) visit(ctx.predicate());
    }

    @Override
    public QlExpr visitComparison(UsergridQLParser.ComparisonContext ctx) {
        return new QlExpr.Comparison(
                ctx.property().getText(),
                parseOp(ctx.comparisonOp()),
                parseValue(ctx.value()));
    }

    @Override
    public QlExpr visitContains(UsergridQLParser.ContainsContext ctx) {
        return new QlExpr.Contains(
                ctx.property().getText(),
                unquote(ctx.STRING().getText()));
    }

    @Override
    public QlExpr visitWithin(UsergridQLParser.WithinContext ctx) {
        double distance = parseDouble(ctx.number(0).getText(), "distance");
        double lat = parseDouble(ctx.number(1).getText(), "latitude");
        double lon = parseDouble(ctx.number(2).getText(), "longitude");

        if (!Double.isFinite(distance) || distance < 0.0) {
            throw new BadRequestException("invalid_geo_query",
                    "within distance must be >= 0 meters: " + distance);
        }
        if (!Double.isFinite(lat) || lat < -90.0 || lat > 90.0) {
            throw new BadRequestException("invalid_geo_query",
                    "latitude must be between -90 and 90: " + lat);
        }
        if (!Double.isFinite(lon) || lon < -180.0 || lon > 180.0) {
            throw new BadRequestException("invalid_geo_query",
                    "longitude must be between -180 and 180: " + lon);
        }
        return new QlExpr.Within(ctx.property().getText(), distance, lat, lon);
    }

    private static ComparisonOp parseOp(UsergridQLParser.ComparisonOpContext ctx) {
        if (ctx.EQ_SYM() != null || ctx.EQ() != null) {
            return ComparisonOp.EQ;
        }
        if (ctx.NE_SYM() != null) {
            return ComparisonOp.NE;
        }
        if (ctx.LT_SYM() != null || ctx.LT() != null) {
            return ComparisonOp.LT;
        }
        if (ctx.LTE_SYM() != null || ctx.LTE() != null) {
            return ComparisonOp.LTE;
        }
        if (ctx.GT_SYM() != null || ctx.GT() != null) {
            return ComparisonOp.GT;
        }
        if (ctx.GTE_SYM() != null || ctx.GTE() != null) {
            return ComparisonOp.GTE;
        }
        throw new IllegalStateException("Unhandled comparison operator: " + ctx.getText());
    }

    private static QlValue parseValue(UsergridQLParser.ValueContext ctx) {
        if (ctx.STRING() != null) {
            return new QlValue.Str(unquote(ctx.STRING().getText()));
        }
        if (ctx.number() != null) {
            return parseNumber(ctx.number());
        }
        if (ctx.TRUE() != null) {
            return new QlValue.Bool(true);
        }
        if (ctx.FALSE() != null) {
            return new QlValue.Bool(false);
        }
        if (ctx.UUID() != null) {
            return new QlValue.UuidVal(UUID.fromString(ctx.UUID().getText()));
        }
        throw new IllegalStateException("Unhandled value: " + ctx.getText());
    }

    private static QlValue parseNumber(UsergridQLParser.NumberContext ctx) {
        String text = ctx.getText();
        if (ctx.FLOAT() != null) {
            return new QlValue.Dec(parseDouble(text, "number"));
        }
        try {
            return new QlValue.Int(Long.parseLong(text));
        } catch (NumberFormatException e) {
            throw new BadRequestException("invalid_number", "Invalid integer literal: " + text, e);
        }
    }

    private static double parseDouble(String text, String label) {
        try {
            return Double.parseDouble(text);
        } catch (NumberFormatException e) {
            throw new BadRequestException("invalid_number", "Invalid " + label + " literal: " + text, e);
        }
    }

    static String unquote(String literal) {
        if (literal == null || literal.length() < 2) {
            return "";
        }
        return literal.substring(1, literal.length() - 1).replace("''", "'");
    }
}
