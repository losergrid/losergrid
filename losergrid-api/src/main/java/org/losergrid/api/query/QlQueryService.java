package org.losergrid.api.query;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import io.opentelemetry.api.trace.SpanKind;
import org.apache.solr.client.solrj.SolrQuery;
import org.apache.solr.client.solrj.SolrServerException;
import org.apache.solr.client.solrj.impl.BaseHttpSolrClient;
import org.apache.solr.client.solrj.response.QueryResponse;
import org.apache.solr.common.SolrDocument;
import org.apache.solr.common.SolrException;
import org.apache.solr.common.params.CursorMarkParams;
import org.losergrid.api.config.CqlStorage;
import org.losergrid.api.config.IndexingPipeline;
import org.losergrid.core.exception.BadRequestException;
import org.losergrid.core.model.Entity;
import org.losergrid.core.model.Page;
import org.losergrid.indexer.Telemetry;
import org.losergrid.ql.QueryScope;
import org.losergrid.ql.SolrQueryCompiler;

/**
 * Compiles Usergrid {@code ql} queries to Solr, executes {@code cursorMark} searches,
 * hydrates authoritative JSON payloads from Cassandra, and projects {@code select} fields.
 */
@ApplicationScoped
public class QlQueryService {

    private final CqlStorage storage;
    private final IndexingPipeline indexing;
    private final ObjectMapper mapper;
    private final Telemetry telemetry;
    private final SolrQueryCompiler compiler = new SolrQueryCompiler();

    @Inject
    public QlQueryService(CqlStorage storage, IndexingPipeline indexing, ObjectMapper mapper,
                          Telemetry telemetry) {
        this.telemetry = telemetry;
        this.storage = storage;
        this.indexing = indexing;
        this.mapper = mapper;
    }

    public Page<ObjectNode> execute(String ql, QueryScope scope, int limit, String cursor) {
        SolrQueryCompiler.CompiledQuery compiled = compiler.compile(ql, scope, limit, cursor);
        if (!indexing.isSolrEnabled() || indexing.solrClient() == null) {
            throw new BadRequestException("solr_disabled", "Solr search is not enabled");
        }

        QueryResponse resp = runSolrQuery(compiled.solrQuery());
        List<String> selectFields = compiled.ast().selectFields();

        List<ObjectNode> items = new ArrayList<>(resp.getResults().size());
        for (SolrDocument doc : resp.getResults()) {
            Object idVal = doc.getFieldValue("entity_id_s");
            Object colVal = doc.getFieldValue("col_s");
            if (idVal == null || colVal == null) {
                continue;
            }
            UUID entityId = UUID.fromString(idVal.toString());
            String col = colVal.toString();
            Optional<Entity> hydrated = storage.entities().findById(scope.appId(), col, entityId);
            if (hydrated.isPresent()) {
                ObjectNode json = hydrated.get().toUsergridJson(mapper);
                items.add(selectFields.isEmpty() ? json : project(json, selectFields));
            }
        }

        String currentCursor = (cursor == null || cursor.isBlank())
                ? CursorMarkParams.CURSOR_MARK_START
                : cursor;
        String nextMark = resp.getNextCursorMark();
        String nextCursor = null;
        if (nextMark != null && !nextMark.equals(currentCursor) && resp.getResults().size() == limit) {
            SolrQuery probeQuery = compiled.solrQuery().getCopy();
            probeQuery.setRows(1);
            probeQuery.set(CursorMarkParams.CURSOR_MARK_PARAM, nextMark);
            QueryResponse probeResp = runSolrQuery(probeQuery);
            if (!probeResp.getResults().isEmpty()) {
                nextCursor = nextMark;
            }
        }

        return new Page<>(items, nextCursor);
    }

    private QueryResponse runSolrQuery(SolrQuery query) {
        try (Telemetry.Op op = telemetry.timedOp("solr.query", Telemetry.SOLR_QUERY, SpanKind.CLIENT)) {
            op.span().setAttribute("db.system", "solr");
            try {
                return indexing.solrClient().query(indexing.solrCollection(), query);
            } catch (Exception | Error e) {
                // A 400 is the caller's bad ql, not a Solr fault, but it still counts as an error here.
                op.fail(e);
                throw e;
            }
        } catch (BaseHttpSolrClient.RemoteSolrException e) {
            if (e.code() == 400) {
                throw new BadRequestException("invalid_query", "Invalid ql query: " + e.getMessage(), e);
            }
            throw new IllegalStateException("Solr query failed", e);
        } catch (SolrException e) {
            if (e.code() == 400) {
                throw new BadRequestException("invalid_query", "Invalid ql query: " + e.getMessage(), e);
            }
            throw new IllegalStateException("Solr query failed", e);
        } catch (SolrServerException e) {
            if (e.getCause() instanceof SolrException se && se.code() == 400) {
                throw new BadRequestException("invalid_query", "Invalid ql query: " + se.getMessage(), e);
            }
            throw new IllegalStateException("Solr query failed", e);
        } catch (IOException e) {
            throw new UncheckedIOException("Solr query failed", e);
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
