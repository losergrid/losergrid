package org.losergrid.search.solr;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import org.apache.solr.client.solrj.SolrQuery;
import org.apache.solr.client.solrj.util.ClientUtils;
import org.apache.solr.common.params.CursorMarkParams;
import org.losergrid.core.exception.BadRequestException;
import org.losergrid.core.index.IndexFieldType;
import org.losergrid.ql.QlParser;
import org.losergrid.ql.QueryScope;
import org.losergrid.ql.ast.ComparisonOp;
import org.losergrid.ql.ast.QlExpr;
import org.losergrid.ql.ast.QlQuery;
import org.losergrid.ql.ast.QlSort;
import org.losergrid.ql.ast.QlValue;

/**
 * Compiles a Usergrid {@link QlQuery} AST and mandatory {@link QueryScope} into a {@link SolrQuery}
 * using deterministic dynamic fields, {@code _route_} shard targeting, and {@code cursorMark} paging.
 */
public final class SolrQueryCompiler {

    public static final int MAX_LIMIT = 1000;

    public record CompiledQuery(QlQuery ast, SolrQuery solrQuery) {
    }

    public CompiledQuery compile(String ql, QueryScope scope, int limit, String cursor) {
        QlQuery ast = QlParser.parseAst(ql);
        return new CompiledQuery(ast, compile(ast, scope, limit, cursor));
    }

    public SolrQuery compile(QlQuery ast, QueryScope scope, int limit, String cursor) {
        Objects.requireNonNull(ast, "ast");
        Objects.requireNonNull(scope, "scope");
        if (limit < 1 || limit > MAX_LIMIT) {
            throw new BadRequestException("invalid_limit",
                    "limit must be between 1 and " + MAX_LIMIT);
        }

        SolrQuery solr = new SolrQuery();

        injectScope(solr, scope);
        solr.setQuery(ast.where() == null ? "*:*" : compileExpr(ast.where()));

        Map<String, IndexFieldType> typeHints = new LinkedHashMap<>();
        collectTypeHints(ast.where(), typeHints);
        applySorting(solr, ast.orderBy(), typeHints);

        solr.setRows(limit);
        solr.setStart(0);
        solr.setFields("entity_id_s", "col_s");
        String cursorMark = (cursor == null || cursor.isBlank())
                ? CursorMarkParams.CURSOR_MARK_START
                : cursor;
        solr.set(CursorMarkParams.CURSOR_MARK_PARAM, cursorMark);

        return solr;
    }

    private static void injectScope(SolrQuery solr, QueryScope scope) {
        String appIdStr = scope.appId().toString();
        solr.addFilterQuery("app_id_s:" + ClientUtils.escapeQueryChars(appIdStr));
        solr.setParam("_route_", appIdStr + "!");

        switch (scope) {
            case QueryScope.CollectionScope c ->
                    solr.addFilterQuery("col_s:" + ClientUtils.escapeQueryChars(c.collection()));
            case QueryScope.OutgoingEdgeScope o ->
                    solr.addFilterQuery("edges_in_ss:" + quote(o.verb() + ":" + o.srcEntityId()));
            case QueryScope.IncomingEdgeScope i ->
                    solr.addFilterQuery("edges_out_ss:" + quote(i.verb() + ":" + i.dstEntityId()));
        }
    }

    private static String compileExpr(QlExpr expr) {
        return switch (expr) {
            case QlExpr.And a -> "(" + compileExpr(a.left()) + " AND " + compileExpr(a.right()) + ")";
            case QlExpr.Or o -> "(" + compileExpr(o.left()) + " OR " + compileExpr(o.right()) + ")";
            case QlExpr.Not n -> "(*:* -(" + compileExpr(n.expr()) + "))";
            case QlExpr.Comparison c -> compileComparison(c);
            case QlExpr.Contains c -> compileContains(c);
            case QlExpr.Within w -> compileWithin(w);
        };
    }

    private static String compileComparison(QlExpr.Comparison cmp) {
        if (cmp.op() == ComparisonOp.NE) {
            String positive = compileComparison(new QlExpr.Comparison(cmp.property(), ComparisonOp.EQ, cmp.value()));
            return "(*:* -(" + positive + "))";
        }

        String prop = cmp.property();
        ComparisonOp op = cmp.op();
        QlValue val = cmp.value();

        if ("uuid".equalsIgnoreCase(prop)) {
            String raw = switch (val) {
                case QlValue.UuidVal u -> u.value().toString();
                case QlValue.Str s -> s.value().toLowerCase(Locale.ROOT);
                default -> throw new BadRequestException("invalid_query",
                        "uuid property requires a UUID or string literal");
            };
            return "entity_id_s:" + formatStringOperand(op, raw);
        }

        if ("type".equalsIgnoreCase(prop)) {
            if (!(val instanceof QlValue.Str s)) {
                throw new BadRequestException("invalid_query", "type property requires a string literal");
            }
            return "type_s:" + formatStringOperand(op, s.value().toLowerCase(Locale.ROOT));
        }

        if ("created".equalsIgnoreCase(prop) || "modified".equalsIgnoreCase(prop)) {
            String base = prop.toLowerCase(Locale.ROOT);
            return switch (val) {
                case QlValue.Int i -> "p." + base + "_l:" + formatLongOperand(op, i.value());
                case QlValue.Dec d -> "p." + base + "_l:" + formatLongOperand(op, Math.round(d.value()));
                case QlValue.Str s -> {
                    Instant instant = parseIsoDate(s.value())
                            .orElseThrow(() -> new BadRequestException("invalid_date",
                                    base + " requires a numeric epoch millis or ISO-8601 timestamp"));
                    yield "p." + base + "_dt:" + formatDateOperand(op, instant);
                }
                default -> throw new BadRequestException("invalid_query",
                        base + " requires a numeric or ISO-8601 timestamp literal");
            };
        }

        return switch (val) {
            case QlValue.Str s -> compileStringOrDateComparison(prop, op, s.value());
            case QlValue.UuidVal u -> compilePair(
                    IndexFieldType.STRING.fieldName(prop, false),
                    IndexFieldType.STRING.fieldName(prop, true),
                    formatStringOperand(op, u.value().toString()));
            case QlValue.Bool b -> {
                if (op != ComparisonOp.EQ) {
                    throw new BadRequestException("invalid_operator",
                            "Boolean comparison only supports '=' or '!='");
                }
                String boolStr = Boolean.toString(b.value());
                yield compilePair(
                        IndexFieldType.BOOLEAN.fieldName(prop, false),
                        IndexFieldType.BOOLEAN.fieldName(prop, true),
                        boolStr);
            }
            case QlValue.Int i -> compileNumericIntComparison(prop, op, i.value());
            case QlValue.Dec d -> compileNumericDecComparison(prop, op, d.value());
        };
    }

    private static String compileStringOrDateComparison(String prop, ComparisonOp op, String raw) {
        Optional<Instant> maybeDate = parseIsoDate(raw);
        if (maybeDate.isPresent()) {
            String dtField = IndexFieldType.DATE.fieldName(prop, false);
            return dtField + ":" + formatDateOperand(op, maybeDate.get());
        }
        String operand = formatStringOperand(op, raw.toLowerCase(Locale.ROOT));
        return compilePair(
                IndexFieldType.STRING.fieldName(prop, false),
                IndexFieldType.STRING.fieldName(prop, true),
                operand);
    }

    private static String compileNumericIntComparison(String prop, ComparisonOp op, long value) {
        String longOp = formatLongOperand(op, value);
        String doubleOp = formatDoubleOperand(op, (double) value);
        return "("
                + IndexFieldType.LONG.fieldName(prop, false) + ":" + longOp
                + " OR " + IndexFieldType.LONG.fieldName(prop, true) + ":" + longOp
                + " OR " + IndexFieldType.DOUBLE.fieldName(prop, false) + ":" + doubleOp
                + " OR " + IndexFieldType.DOUBLE.fieldName(prop, true) + ":" + doubleOp
                + ")";
    }

    private static String compileNumericDecComparison(String prop, ComparisonOp op, double value) {
        String doubleOp = formatDoubleOperand(op, value);
        List<String> clauses = new ArrayList<>(4);
        clauses.add(IndexFieldType.DOUBLE.fieldName(prop, false) + ":" + doubleOp);
        clauses.add(IndexFieldType.DOUBLE.fieldName(prop, true) + ":" + doubleOp);

        if (op == ComparisonOp.EQ) {
            if (value == Math.rint(value) && value >= Long.MIN_VALUE && value <= Long.MAX_VALUE) {
                String longOp = formatLongOperand(ComparisonOp.EQ, (long) value);
                clauses.add(IndexFieldType.LONG.fieldName(prop, false) + ":" + longOp);
                clauses.add(IndexFieldType.LONG.fieldName(prop, true) + ":" + longOp);
            }
        } else {
            String intRange = switch (op) {
                case GT -> "[" + ((long) Math.floor(value) + 1L) + " TO *]";
                case GTE -> "[" + ((long) Math.ceil(value)) + " TO *]";
                case LT -> "[* TO " + ((long) Math.ceil(value) - 1L) + "]";
                case LTE -> "[* TO " + ((long) Math.floor(value)) + "]";
                default -> throw new IllegalStateException("Unexpected op: " + op);
            };
            clauses.add(IndexFieldType.LONG.fieldName(prop, false) + ":" + intRange);
            clauses.add(IndexFieldType.LONG.fieldName(prop, true) + ":" + intRange);
        }

        return "(" + String.join(" OR ", clauses) + ")";
    }

    private static String compileContains(QlExpr.Contains contains) {
        String pattern = contains.pattern();
        if (pattern.isBlank()) {
            throw new BadRequestException("invalid_query", "contains pattern must not be blank");
        }
        String singleField = IndexFieldType.TEXT.fieldName(contains.property(), false);
        String multiField = IndexFieldType.TEXT.fieldName(contains.property(), true);

        if (pattern.indexOf('*') >= 0 || pattern.indexOf('?') >= 0) {
            String[] tokens = pattern.trim().split("\\s+");
            List<String> escapedTokens = new ArrayList<>(tokens.length);
            for (String token : tokens) {
                if (!token.isEmpty()) {
                    escapedTokens.add(escapeWildcardToken(token.toLowerCase(Locale.ROOT)));
                }
            }
            if (escapedTokens.isEmpty()) {
                throw new BadRequestException("invalid_query", "contains pattern must not be blank");
            }
            String expr = escapedTokens.size() == 1
                    ? escapedTokens.getFirst()
                    : "(" + String.join(" AND ", escapedTokens) + ")";
            return "(" + singleField + ":" + expr + " OR " + multiField + ":" + expr + ")";
        }

        String phrase = quote(pattern.trim());
        return "(" + singleField + ":" + phrase + " OR " + multiField + ":" + phrase + ")";
    }

    private static String compileWithin(QlExpr.Within within) {
        double km = within.distanceMeters() / 1000.0;
        String geoField = IndexFieldType.GEO_POINT.fieldName(within.property(), false);
        String localParams = "{!geofilt sfield=" + geoField
                + " pt=" + within.latitude() + "," + within.longitude()
                + " d=" + km + "}";
        return "_query_:" + quote(localParams);
    }

    private static void collectTypeHints(QlExpr expr, Map<String, IndexFieldType> hints) {
        if (expr == null) {
            return;
        }
        switch (expr) {
            case QlExpr.And a -> {
                collectTypeHints(a.left(), hints);
                collectTypeHints(a.right(), hints);
            }
            case QlExpr.Or o -> {
                collectTypeHints(o.left(), hints);
                collectTypeHints(o.right(), hints);
            }
            case QlExpr.Not n -> collectTypeHints(n.expr(), hints);
            case QlExpr.Comparison c -> {
                IndexFieldType hint = switch (c.value()) {
                    case QlValue.Dec ignored -> IndexFieldType.DOUBLE;
                    case QlValue.Int ignored -> IndexFieldType.LONG;
                    case QlValue.Bool ignored -> IndexFieldType.BOOLEAN;
                    case QlValue.UuidVal ignored -> IndexFieldType.STRING;
                    case QlValue.Str s -> parseIsoDate(s.value()).isPresent()
                            ? IndexFieldType.DATE
                            : IndexFieldType.STRING;
                };
                hints.putIfAbsent(c.property(), hint);
            }
            case QlExpr.Contains c -> hints.putIfAbsent(c.property(), IndexFieldType.STRING);
            case QlExpr.Within ignored -> {
            }
        }
    }

    private static void applySorting(
            SolrQuery solr, List<QlSort> orderBy, Map<String, IndexFieldType> hints) {
        if (orderBy.isEmpty()) {
            solr.addSort("p.created_l", SolrQuery.ORDER.desc);
            solr.addSort("id", SolrQuery.ORDER.desc);
            return;
        }

        boolean hasIdSort = false;
        for (QlSort sort : orderBy) {
            SolrQuery.ORDER order = sort.direction() == QlSort.Direction.DESC
                    ? SolrQuery.ORDER.desc
                    : SolrQuery.ORDER.asc;
            String prop = sort.property();

            if ("id".equalsIgnoreCase(prop)) {
                solr.addSort("id", order);
                hasIdSort = true;
            } else if ("uuid".equalsIgnoreCase(prop)) {
                solr.addSort("entity_id_s", order);
            } else if ("type".equalsIgnoreCase(prop)) {
                solr.addSort("type_s", order);
            } else if ("created".equalsIgnoreCase(prop)) {
                solr.addSort("p.created_l", order);
            } else if ("modified".equalsIgnoreCase(prop)) {
                solr.addSort("p.modified_l", order);
            } else {
                IndexFieldType hint = hints.get(prop);
                if (hint == IndexFieldType.DOUBLE) {
                    solr.addSort(IndexFieldType.DOUBLE.fieldName(prop, false), order);
                    solr.addSort(IndexFieldType.LONG.fieldName(prop, false), order);
                } else if (hint == IndexFieldType.LONG) {
                    solr.addSort(IndexFieldType.LONG.fieldName(prop, false), order);
                    solr.addSort(IndexFieldType.DOUBLE.fieldName(prop, false), order);
                } else if (hint == IndexFieldType.STRING) {
                    solr.addSort(IndexFieldType.STRING.fieldName(prop, false), order);
                } else if (hint == IndexFieldType.BOOLEAN) {
                    solr.addSort(IndexFieldType.BOOLEAN.fieldName(prop, false), order);
                } else if (hint == IndexFieldType.DATE) {
                    solr.addSort(IndexFieldType.DATE.fieldName(prop, false), order);
                } else {
                    solr.addSort(IndexFieldType.DOUBLE.fieldName(prop, false), order);
                    solr.addSort(IndexFieldType.LONG.fieldName(prop, false), order);
                    solr.addSort(IndexFieldType.STRING.fieldName(prop, false), order);
                }
            }
        }

        if (!hasIdSort) {
            solr.addSort("id", SolrQuery.ORDER.asc);
        }
    }

    private static String compilePair(String singleField, String multiField, String operand) {
        return "(" + singleField + ":" + operand + " OR " + multiField + ":" + operand + ")";
    }

    private static String formatStringOperand(ComparisonOp op, String value) {
        String q = quote(value);
        return switch (op) {
            case EQ -> q;
            case GT -> "{" + q + " TO *}";
            case GTE -> "[" + q + " TO *]";
            case LT -> "[* TO " + q + "}";
            case LTE -> "[* TO " + q + "]";
            case NE -> throw new IllegalStateException("NE must be unwrapped before formatting");
        };
    }

    private static String formatDateOperand(ComparisonOp op, Instant instant) {
        String q = quote(DateTimeFormatter.ISO_INSTANT.format(instant));
        return switch (op) {
            case EQ -> q;
            case GT -> "{" + q + " TO *}";
            case GTE -> "[" + q + " TO *]";
            case LT -> "[* TO " + q + "}";
            case LTE -> "[* TO " + q + "]";
            case NE -> throw new IllegalStateException("NE must be unwrapped before formatting");
        };
    }

    private static String formatLongOperand(ComparisonOp op, long value) {
        return switch (op) {
            case EQ -> Long.toString(value);
            case GT -> "{" + value + " TO *}";
            case GTE -> "[" + value + " TO *]";
            case LT -> "[* TO " + value + "}";
            case LTE -> "[* TO " + value + "]";
            case NE -> throw new IllegalStateException("NE must be unwrapped before formatting");
        };
    }

    private static String formatDoubleOperand(ComparisonOp op, double value) {
        return switch (op) {
            case EQ -> Double.toString(value);
            case GT -> "{" + value + " TO *}";
            case GTE -> "[" + value + " TO *]";
            case LT -> "[* TO " + value + "}";
            case LTE -> "[* TO " + value + "]";
            case NE -> throw new IllegalStateException("NE must be unwrapped before formatting");
        };
    }

    private static String quote(String s) {
        return "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
    }

    private static String escapeWildcardToken(String token) {
        StringBuilder sb = new StringBuilder(token.length());
        for (int i = 0; i < token.length(); i++) {
            char c = token.charAt(i);
            if (c == '*' || c == '?') {
                sb.append(c);
            } else if ("+-&&||!(){}[]^\"~:\\/".indexOf(c) >= 0) {
                sb.append('\\').append(c);
            } else {
                sb.append(c);
            }
        }
        return sb.toString();
    }

    private static Optional<Instant> parseIsoDate(String text) {
        if (text == null || text.length() < 11 || text.indexOf('T') < 0) {
            return Optional.empty();
        }
        try {
            return Optional.of(Instant.parse(text));
        } catch (DateTimeParseException ignored) {
            try {
                return Optional.of(OffsetDateTime.parse(text).toInstant());
            } catch (DateTimeParseException ignored2) {
                return Optional.empty();
            }
        }
    }
}
