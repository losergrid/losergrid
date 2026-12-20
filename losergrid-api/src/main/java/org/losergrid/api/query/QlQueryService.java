package org.losergrid.api.query;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.opentelemetry.api.trace.SpanKind;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Supplier;
import org.losergrid.api.config.CqlStorage;
import org.losergrid.api.config.IndexingPipeline;
import org.losergrid.core.exception.BadRequestException;
import org.losergrid.core.model.Entity;
import org.losergrid.core.model.Page;
import org.losergrid.indexer.Telemetry;
import org.losergrid.ql.QlParser;
import org.losergrid.ql.QueryScope;
import org.losergrid.ql.ast.QlQuery;
import org.losergrid.search.EntityRef;
import org.losergrid.search.SearchBackend;
import org.losergrid.search.SearchPage;

/**
 * Parses Usergrid {@code ql} queries, executes them via the configured {@link SearchBackend},
 * hydrates authoritative JSON payloads from Cassandra, and projects {@code select} fields.
 */
@ApplicationScoped
public class QlQueryService {

    public static final int MAX_LIMIT = 1000;

    private final CqlStorage storage;
    private final IndexingPipeline indexing;
    private final ObjectMapper mapper;
    private final Telemetry telemetry;

    @Inject
    public QlQueryService(CqlStorage storage, IndexingPipeline indexing, ObjectMapper mapper,
                          Telemetry telemetry) {
        this.telemetry = telemetry;
        this.storage = storage;
        this.indexing = indexing;
        this.mapper = mapper;
    }

    public Page<ObjectNode> execute(String ql, QueryScope scope, int limit, String cursor) {
        Objects.requireNonNull(scope, "scope");
        if (limit < 1 || limit > MAX_LIMIT) {
            throw new BadRequestException("invalid_limit",
                    "limit must be between 1 and " + MAX_LIMIT);
        }

        QlQuery ast = QlParser.parseAst(ql);
        SearchBackend backend = indexing.searchBackend();
        if (!indexing.isSearchEnabled() || backend == null) {
            throw new BadRequestException("search_disabled", "Search is not enabled");
        }

        SearchPage searchPage = runSearchOp(backend, () ->
                backend.queryEngine().execute(ast, scope, limit, cursor));
        List<String> selectFields = ast.selectFields();

        List<ObjectNode> items = new ArrayList<>(searchPage.hits().size());
        for (EntityRef ref : searchPage.hits()) {
            Optional<Entity> hydrated = storage.entities().findById(scope.appId(), ref.collection(), ref.entityId());
            if (hydrated.isPresent()) {
                ObjectNode json = hydrated.get().toUsergridJson(mapper);
                items.add(selectFields.isEmpty() ? json : project(json, selectFields));
            }
        }

        String candidateCursor = searchPage.nextCursor();
        String nextCursor = candidateCursor;
        if (candidateCursor != null && !searchPage.cursorVerified()) {
            boolean more = runSearchOp(backend, () ->
                    backend.queryEngine().hasMore(ast, scope, candidateCursor));
            if (!more) {
                nextCursor = null;
            }
        }

        return new Page<>(items, nextCursor);
    }

    private <T> T runSearchOp(SearchBackend backend, Supplier<T> action) {
        String backendName = backend.name();
        try (Telemetry.Op op = telemetry.timedOp(
                "search.query", Telemetry.SEARCH_QUERY, SpanKind.CLIENT, "backend", backendName)) {
            op.span().setAttribute("db.system", backendName);
            try {
                return action.get();
            } catch (RuntimeException | Error e) {
                // A 400 is the caller's bad ql, not a backend fault, but it still counts as an error here.
                op.fail(e);
                throw e;
            }
        }
    }

    private ObjectNode project(ObjectNode source, List<String> selectFields) {
        ObjectNode out = mapper.createObjectNode();
        for (String path : selectFields) {
            String[] parts = path.split("\\.");
            JsonNode value = findField(source, parts, 0);
            if (value != null) {
                putField(out, parts, 0, value.deepCopy());
            }
        }
        return out;
    }

    private static JsonNode findField(JsonNode node, String[] parts, int idx) {
        if (!(node instanceof ObjectNode obj)) {
            return null;
        }
        String target = parts[idx];
        JsonNode child = obj.get(target);
        if (child == null) {
            Iterator<Map.Entry<String, JsonNode>> fields = obj.fields();
            while (fields.hasNext()) {
                Map.Entry<String, JsonNode> entry = fields.next();
                if (entry.getKey().equalsIgnoreCase(target)) {
                    child = entry.getValue();
                    break;
                }
            }
        }
        if (child == null) {
            return null;
        }
        return (idx == parts.length - 1) ? child : findField(child, parts, idx + 1);
    }

    private static void putField(ObjectNode target, String[] parts, int idx, JsonNode value) {
        String key = parts[idx];
        if (idx == parts.length - 1) {
            target.set(key, value);
            return;
        }
        JsonNode existing = target.get(key);
        ObjectNode next;
        if (existing instanceof ObjectNode obj) {
            next = obj;
        } else {
            next = target.objectNode();
            target.set(key, next);
        }
        putField(next, parts, idx + 1, value);
    }
}
