package org.losergrid.search.opensearch;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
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
 * Compiles a Usergrid {@link QlQuery} AST and mandatory {@link QueryScope} into an OpenSearch
 * Query DSL {@code _search} request body with deterministic dynamic fields, {@code unmapped_type}
 * sort guards, and Point-in-Time + {@code search_after} cursor pagination.
 */
public final class OpenSearchQueryCompiler {

    public static final int MAX_LIMIT = 1000;

    private final ObjectMapper mapper;

    public OpenSearchQueryCompiler(ObjectMapper mapper) {
        this.mapper = Objects.requireNonNull(mapper, "mapper");
    }

    public ObjectNode compile(String ql, QueryScope scope, int size) {
        return compile(QlParser.parseAst(ql), scope, size, null, null, null);
    }

    public ObjectNode compile(
            QlQuery ast,
            QueryScope scope,
            int size,
            String pitId,
            String pitKeepAlive,
            ArrayNode searchAfter) {
        Objects.requireNonNull(ast, "ast");
        Objects.requireNonNull(scope, "scope");
        if (size < 1 || size > MAX_LIMIT + 1) {
            throw new BadRequestException("invalid_limit",
                    "limit must be between 1 and " + MAX_LIMIT);
        }

        ObjectNode request = mapper.createObjectNode();
        request.put("size", size);
        request.put("track_total_hits", false);

        ArrayNode sourceFields = request.putArray("_source");
        sourceFields.add("entity_id_s");
        sourceFields.add("col_s");

        if (pitId != null && !pitId.isBlank()) {
            attachPit(request, pitId, pitKeepAlive);
        }

        ObjectNode bool = request.putObject("query").putObject("bool");
        ArrayNode filters = bool.putArray("filter");
        injectScope(filters, scope);

        if (ast.where() != null) {
            bool.putArray("must").add(compileExpr(ast.where()));
        }

        Map<String, IndexFieldType> typeHints = new LinkedHashMap<>();
        collectTypeHints(ast.where(), typeHints);
        ArrayNode sort = request.putArray("sort");
        applySorting(sort, ast.orderBy(), typeHints);

        if (searchAfter != null && !searchAfter.isEmpty()) {
            request.set("search_after", searchAfter);
        }

        return request;
    }

    static void attachPit(ObjectNode request, String pitId, String pitKeepAlive) {
        ObjectNode pit = request.putObject("pit");
        pit.put("id", pitId);
        if (pitKeepAlive != null && !pitKeepAlive.isBlank()) {
            pit.put("keep_alive", pitKeepAlive);
        }
    }

    private void injectScope(ArrayNode filters, QueryScope scope) {
        filters.add(term("app_id_s", scope.appId().toString()));
        switch (scope) {
            case QueryScope.CollectionScope c -> filters.add(term("col_s", c.collection()));
            case QueryScope.OutgoingEdgeScope o -> filters.add(term("edges_in_ss", o.verb() + ":" + o.srcEntityId()));
            case QueryScope.IncomingEdgeScope i -> filters.add(term("edges_out_ss", i.verb() + ":" + i.dstEntityId()));
        }
    }

    private ObjectNode compileExpr(QlExpr expr) {
        return switch (expr) {
            case QlExpr.And a -> {
                ObjectNode node = mapper.createObjectNode();
                ArrayNode must = node.putObject("bool").putArray("must");
                must.add(compileExpr(a.left()));
                must.add(compileExpr(a.right()));
                yield node;
            }
            case QlExpr.Or o -> {
                ObjectNode node = mapper.createObjectNode();
                ObjectNode bool = node.putObject("bool");
                ArrayNode should = bool.putArray("should");
                should.add(compileExpr(o.left()));
                should.add(compileExpr(o.right()));
                bool.put("minimum_should_match", 1);
                yield node;
            }
            case QlExpr.Not n -> mustNot(compileExpr(n.expr()));
            case QlExpr.Comparison c -> compileComparison(c);
            case QlExpr.Contains c -> compileContains(c);
            case QlExpr.Within w -> compileWithin(w);
        };
    }

    private ObjectNode compileComparison(QlExpr.Comparison cmp) {
        if (cmp.op() == ComparisonOp.NE) {
            return mustNot(compileComparison(new QlExpr.Comparison(cmp.property(), ComparisonOp.EQ, cmp.value())));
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
            return stringComparison("entity_id_s", op, raw);
        }

        if ("type".equalsIgnoreCase(prop)) {
            if (!(val instanceof QlValue.Str s)) {
                throw new BadRequestException("invalid_query", "type property requires a string literal");
            }
            return stringComparison("type_s", op, s.value().toLowerCase(Locale.ROOT));
        }

        if ("created".equalsIgnoreCase(prop) || "modified".equalsIgnoreCase(prop)) {
            String base = prop.toLowerCase(Locale.ROOT);
            return switch (val) {
                case QlValue.Int i -> longComparison("p." + base + "_l", op, i.value());
                case QlValue.Dec d -> longComparison("p." + base + "_l", op, Math.round(d.value()));
                case QlValue.Str s -> {
                    Instant instant = parseIsoDate(s.value())
                            .orElseThrow(() -> new BadRequestException("invalid_date",
                                    base + " requires a numeric epoch millis or ISO-8601 timestamp"));
                    yield dateComparison("p." + base + "_dt", op, instant);
                }
                default -> throw new BadRequestException("invalid_query",
                        base + " requires a numeric or ISO-8601 timestamp literal");
            };
        }

        return switch (val) {
            case QlValue.Str s -> compileStringOrDateComparison(prop, op, s.value());
            case QlValue.UuidVal u -> shouldAny(List.of(
                    stringComparison(IndexFieldType.STRING.fieldName(prop, false), op, u.value().toString()),
                    stringComparison(IndexFieldType.STRING.fieldName(prop, true), op, u.value().toString())));
            case QlValue.Bool b -> {
                if (op != ComparisonOp.EQ) {
                    throw new BadRequestException("invalid_operator",
                            "Boolean comparison only supports '=' or '!='");
                }
                yield shouldAny(List.of(
                        termBool(IndexFieldType.BOOLEAN.fieldName(prop, false), b.value()),
                        termBool(IndexFieldType.BOOLEAN.fieldName(prop, true), b.value())));
            }
            case QlValue.Int i -> compileNumericIntComparison(prop, op, i.value());
            case QlValue.Dec d -> compileNumericDecComparison(prop, op, d.value());
        };
    }

    private ObjectNode compileStringOrDateComparison(String prop, ComparisonOp op, String raw) {
        Optional<Instant> maybeDate = parseIsoDate(raw);
        if (maybeDate.isPresent()) {
            return dateComparison(IndexFieldType.DATE.fieldName(prop, false), op, maybeDate.get());
        }
        String lower = raw.toLowerCase(Locale.ROOT);
        return shouldAny(List.of(
                stringComparison(IndexFieldType.STRING.fieldName(prop, false), op, lower),
                stringComparison(IndexFieldType.STRING.fieldName(prop, true), op, lower)));
    }

    private ObjectNode compileNumericIntComparison(String prop, ComparisonOp op, long value) {
        return shouldAny(List.of(
                longComparison(IndexFieldType.LONG.fieldName(prop, false), op, value),
                longComparison(IndexFieldType.LONG.fieldName(prop, true), op, value),
                doubleComparison(IndexFieldType.DOUBLE.fieldName(prop, false), op, (double) value),
                doubleComparison(IndexFieldType.DOUBLE.fieldName(prop, true), op, (double) value)));
    }

    private ObjectNode compileNumericDecComparison(String prop, ComparisonOp op, double value) {
        List<ObjectNode> clauses = new ArrayList<>(4);
        clauses.add(doubleComparison(IndexFieldType.DOUBLE.fieldName(prop, false), op, value));
        clauses.add(doubleComparison(IndexFieldType.DOUBLE.fieldName(prop, true), op, value));

        if (op == ComparisonOp.EQ) {
            if (value == Math.rint(value) && value >= Long.MIN_VALUE && value <= Long.MAX_VALUE) {
                long asLong = (long) value;
                clauses.add(longComparison(IndexFieldType.LONG.fieldName(prop, false), ComparisonOp.EQ, asLong));
                clauses.add(longComparison(IndexFieldType.LONG.fieldName(prop, true), ComparisonOp.EQ, asLong));
            }
        } else {
            switch (op) {
                case GT -> {
                    long bound = (long) Math.floor(value) + 1L;
                    clauses.add(longRange(IndexFieldType.LONG.fieldName(prop, false), "gte", bound));
                    clauses.add(longRange(IndexFieldType.LONG.fieldName(prop, true), "gte", bound));
                }
                case GTE -> {
                    long bound = (long) Math.ceil(value);
                    clauses.add(longRange(IndexFieldType.LONG.fieldName(prop, false), "gte", bound));
                    clauses.add(longRange(IndexFieldType.LONG.fieldName(prop, true), "gte", bound));
                }
                case LT -> {
                    long bound = (long) Math.ceil(value) - 1L;
                    clauses.add(longRange(IndexFieldType.LONG.fieldName(prop, false), "lte", bound));
                    clauses.add(longRange(IndexFieldType.LONG.fieldName(prop, true), "lte", bound));
                }
                case LTE -> {
                    long bound = (long) Math.floor(value);
                    clauses.add(longRange(IndexFieldType.LONG.fieldName(prop, false), "lte", bound));
                    clauses.add(longRange(IndexFieldType.LONG.fieldName(prop, true), "lte", bound));
                }
                default -> throw new IllegalStateException("Unexpected op: " + op);
            }
        }

        return shouldAny(clauses);
    }

    private ObjectNode compileContains(QlExpr.Contains contains) {
        String pattern = contains.pattern();
        if (pattern.isBlank()) {
            throw new BadRequestException("invalid_query", "contains pattern must not be blank");
        }
        String singleField = IndexFieldType.TEXT.fieldName(contains.property(), false);
        String multiField = IndexFieldType.TEXT.fieldName(contains.property(), true);

        if (pattern.indexOf('*') >= 0 || pattern.indexOf('?') >= 0) {
            String[] tokens = pattern.trim().split("\\s+");
            List<ObjectNode> tokenClauses = new ArrayList<>(tokens.length);
            for (String token : tokens) {
                if (!token.isEmpty()) {
                    String lower = token.toLowerCase(Locale.ROOT);
                    tokenClauses.add(shouldAny(List.of(
                            wildcard(singleField, lower),
                            wildcard(multiField, lower))));
                }
            }
            if (tokenClauses.isEmpty()) {
                throw new BadRequestException("invalid_query", "contains pattern must not be blank");
            }
            if (tokenClauses.size() == 1) {
                return tokenClauses.getFirst();
            }
            ObjectNode andNode = mapper.createObjectNode();
            ArrayNode must = andNode.putObject("bool").putArray("must");
            tokenClauses.forEach(must::add);
            return andNode;
        }

        String trimmed = pattern.trim();
        return shouldAny(List.of(
                matchPhrase(singleField, trimmed),
                matchPhrase(multiField, trimmed)));
    }

    private ObjectNode compileWithin(QlExpr.Within within) {
        String geoField = IndexFieldType.GEO_POINT.fieldName(within.property(), false);
        ObjectNode node = mapper.createObjectNode();
        ObjectNode geo = node.putObject("geo_distance");
        geo.put("distance", within.distanceMeters() + "m");
        geo.put("ignore_unmapped", true);
        ObjectNode pt = geo.putObject(geoField);
        pt.put("lat", within.latitude());
        pt.put("lon", within.longitude());
        return node;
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

    private void applySorting(
            ArrayNode sortArray, List<QlSort> orderBy, Map<String, IndexFieldType> hints) {
        if (orderBy.isEmpty()) {
            addSort(sortArray, "p.created_l", "desc", "long");
            addSort(sortArray, "id", "desc", null);
            return;
        }

        boolean hasIdSort = false;
        for (QlSort sort : orderBy) {
            String dir = sort.direction() == QlSort.Direction.DESC ? "desc" : "asc";
            String prop = sort.property();

            if ("id".equalsIgnoreCase(prop)) {
                addSort(sortArray, "id", dir, null);
                hasIdSort = true;
            } else if ("uuid".equalsIgnoreCase(prop)) {
                addSort(sortArray, "entity_id_s", dir, null);
            } else if ("type".equalsIgnoreCase(prop)) {
                addSort(sortArray, "type_s", dir, null);
            } else if ("created".equalsIgnoreCase(prop)) {
                addSort(sortArray, "p.created_l", dir, "long");
            } else if ("modified".equalsIgnoreCase(prop)) {
                addSort(sortArray, "p.modified_l", dir, "long");
            } else {
                IndexFieldType hint = hints.get(prop);
                if (hint == IndexFieldType.DOUBLE) {
                    addSort(sortArray, IndexFieldType.DOUBLE.fieldName(prop, false), dir, "double");
                    addSort(sortArray, IndexFieldType.LONG.fieldName(prop, false), dir, "long");
                } else if (hint == IndexFieldType.LONG) {
                    addSort(sortArray, IndexFieldType.LONG.fieldName(prop, false), dir, "long");
                    addSort(sortArray, IndexFieldType.DOUBLE.fieldName(prop, false), dir, "double");
                } else if (hint == IndexFieldType.STRING) {
                    addSort(sortArray, IndexFieldType.STRING.fieldName(prop, false), dir, "keyword");
                } else if (hint == IndexFieldType.BOOLEAN) {
                    addSort(sortArray, IndexFieldType.BOOLEAN.fieldName(prop, false), dir, "boolean");
                } else if (hint == IndexFieldType.DATE) {
                    addSort(sortArray, IndexFieldType.DATE.fieldName(prop, false), dir, "date");
                } else {
                    addSort(sortArray, IndexFieldType.DOUBLE.fieldName(prop, false), dir, "double");
                    addSort(sortArray, IndexFieldType.LONG.fieldName(prop, false), dir, "long");
                    addSort(sortArray, IndexFieldType.STRING.fieldName(prop, false), dir, "keyword");
                }
            }
        }

        if (!hasIdSort) {
            addSort(sortArray, "id", "asc", null);
        }
    }

    private void addSort(ArrayNode sortArray, String field, String order, String unmappedType) {
        ObjectNode entry = mapper.createObjectNode();
        ObjectNode spec = entry.putObject(field);
        spec.put("order", order);
        if (unmappedType != null) {
            spec.put("unmapped_type", unmappedType);
        }
        sortArray.add(entry);
    }

    private ObjectNode term(String field, String value) {
        ObjectNode node = mapper.createObjectNode();
        node.putObject("term").put(field, value);
        return node;
    }

    private ObjectNode termBool(String field, boolean value) {
        ObjectNode node = mapper.createObjectNode();
        node.putObject("term").put(field, value);
        return node;
    }

    private ObjectNode stringComparison(String field, ComparisonOp op, String value) {
        if (op == ComparisonOp.EQ) {
            return term(field, value);
        }
        ObjectNode node = mapper.createObjectNode();
        node.putObject("range").putObject(field).put(rangeKey(op), value);
        return node;
    }

    private ObjectNode dateComparison(String field, ComparisonOp op, Instant instant) {
        String formatted = DateTimeFormatter.ISO_INSTANT.format(instant);
        if (op == ComparisonOp.EQ) {
            return term(field, formatted);
        }
        ObjectNode node = mapper.createObjectNode();
        node.putObject("range").putObject(field).put(rangeKey(op), formatted);
        return node;
    }

    private ObjectNode longComparison(String field, ComparisonOp op, long value) {
        if (op == ComparisonOp.EQ) {
            ObjectNode node = mapper.createObjectNode();
            node.putObject("term").put(field, value);
            return node;
        }
        return longRange(field, rangeKey(op), value);
    }

    private ObjectNode longRange(String field, String rangeOp, long value) {
        ObjectNode node = mapper.createObjectNode();
        node.putObject("range").putObject(field).put(rangeOp, value);
        return node;
    }

    private ObjectNode doubleComparison(String field, ComparisonOp op, double value) {
        if (op == ComparisonOp.EQ) {
            ObjectNode node = mapper.createObjectNode();
            node.putObject("term").put(field, value);
            return node;
        }
        ObjectNode node = mapper.createObjectNode();
        node.putObject("range").putObject(field).put(rangeKey(op), value);
        return node;
    }

    private ObjectNode wildcard(String field, String pattern) {
        ObjectNode node = mapper.createObjectNode();
        node.putObject("wildcard").putObject(field).put("value", pattern);
        return node;
    }

    private ObjectNode matchPhrase(String field, String phrase) {
        ObjectNode node = mapper.createObjectNode();
        node.putObject("match_phrase").put(field, phrase);
        return node;
    }

    private ObjectNode mustNot(ObjectNode inner) {
        ObjectNode node = mapper.createObjectNode();
        node.putObject("bool").putArray("must_not").add(inner);
        return node;
    }

    private ObjectNode shouldAny(List<ObjectNode> clauses) {
        ObjectNode node = mapper.createObjectNode();
        ObjectNode bool = node.putObject("bool");
        ArrayNode should = bool.putArray("should");
        clauses.forEach(should::add);
        bool.put("minimum_should_match", 1);
        return node;
    }

    private static String rangeKey(ComparisonOp op) {
        return switch (op) {
            case GT -> "gt";
            case GTE -> "gte";
            case LT -> "lt";
            case LTE -> "lte";
            case EQ, NE -> throw new IllegalStateException("Unexpected range op: " + op);
        };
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
