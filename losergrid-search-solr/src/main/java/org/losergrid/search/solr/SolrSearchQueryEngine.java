package org.losergrid.search.solr;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import org.apache.solr.client.solrj.SolrClient;
import org.apache.solr.client.solrj.SolrQuery;
import org.apache.solr.client.solrj.SolrServerException;
import org.apache.solr.client.solrj.impl.BaseHttpSolrClient;
import org.apache.solr.client.solrj.response.QueryResponse;
import org.apache.solr.common.SolrDocument;
import org.apache.solr.common.SolrException;
import org.apache.solr.common.params.CursorMarkParams;
import org.losergrid.core.exception.BadRequestException;
import org.losergrid.ql.QueryScope;
import org.losergrid.ql.ast.QlQuery;
import org.losergrid.search.EntityRef;
import org.losergrid.search.SearchPage;
import org.losergrid.search.SearchQueryEngine;

/**
 * Apache Solr 9 implementation of {@link SearchQueryEngine}.
 */
public final class SolrSearchQueryEngine implements SearchQueryEngine {

    private final SolrClient solr;
    private final String collection;
    private final SolrQueryCompiler compiler = new SolrQueryCompiler();

    public SolrSearchQueryEngine(SolrClient solr, String collection) {
        this.solr = Objects.requireNonNull(solr, "solr");
        this.collection = Objects.requireNonNull(collection, "collection");
    }

    @Override
    public SearchPage execute(QlQuery ast, QueryScope scope, int limit, String cursor) {
        SolrQuery solrQuery = compiler.compile(ast, scope, limit, cursor);
        QueryResponse resp = runQuery(solrQuery);

        List<EntityRef> hits = new ArrayList<>(resp.getResults().size());
        for (SolrDocument doc : resp.getResults()) {
            Object idVal = doc.getFieldValue("entity_id_s");
            Object colVal = doc.getFieldValue("col_s");
            if (idVal == null || colVal == null) {
                continue;
            }
            hits.add(new EntityRef(colVal.toString(), UUID.fromString(idVal.toString())));
        }

        String currentCursor = (cursor == null || cursor.isBlank())
                ? CursorMarkParams.CURSOR_MARK_START
                : cursor;
        String nextMark = resp.getNextCursorMark();
        if (nextMark != null && !nextMark.equals(currentCursor) && resp.getResults().size() == limit) {
            return SearchPage.unverified(hits, nextMark);
        }
        return SearchPage.verified(hits, null);
    }

    @Override
    public boolean hasMore(QlQuery ast, QueryScope scope, String cursor) {
        SolrQuery probe = compiler.compile(ast, scope, 1, cursor);
        return !runQuery(probe).getResults().isEmpty();
    }

    private QueryResponse runQuery(SolrQuery query) {
        try {
            return solr.query(collection, query);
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
}
