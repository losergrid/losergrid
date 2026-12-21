package org.losergrid.search.solr;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.UUID;
import org.apache.solr.client.solrj.SolrQuery;
import org.apache.solr.common.params.CursorMarkParams;
import org.junit.jupiter.api.Test;
import org.losergrid.core.exception.BadRequestException;
import org.losergrid.ql.QueryScope;

class SolrQueryCompilerTest {

    private static final UUID APP_ID = UUID.fromString("7f9c2a10-4b21-11f1-8a11-0242ac120002");
    private static final UUID USER_ID = UUID.fromString("a81b3e00-4b22-11f1-8a11-0242ac120002");
    private final SolrQueryCompiler compiler = new SolrQueryCompiler();

    @Test
    void injectsCollectionOutgoingAndIncomingScopesAndRoute() {
        SolrQuery col = compiler.compile("cuisine = 'Thai'", QueryScope.collection(APP_ID, "restaurants"), 20, null)
                .solrQuery();
        assertThat(col.getFilterQueries()).containsExactly(
                "app_id_s:7f9c2a10\\-4b21\\-11f1\\-8a11\\-0242ac120002",
                "col_s:restaurants");
        assertThat(col.get("_route_")).isEqualTo(APP_ID + "!");
        assertThat(col.getRows()).isEqualTo(20);
        assertThat(col.getStart()).isEqualTo(0);
        assertThat(col.get(CursorMarkParams.CURSOR_MARK_PARAM)).isEqualTo(CursorMarkParams.CURSOR_MARK_START);
        assertThat(col.getFields()).isEqualTo("entity_id_s,col_s");

        SolrQuery out = compiler.compile("", QueryScope.outgoingEdges(APP_ID, USER_ID, "following"), 10, "cur1")
                .solrQuery();
        assertThat(out.getFilterQueries()).contains("edges_in_ss:\"following:" + USER_ID + "\"");
        assertThat(out.get(CursorMarkParams.CURSOR_MARK_PARAM)).isEqualTo("cur1");

        SolrQuery in = compiler.compile("", QueryScope.incomingEdges(APP_ID, USER_ID, "likes"), 10, null)
                .solrQuery();
        assertThat(in.getFilterQueries()).contains("edges_out_ss:\"likes:" + USER_ID + "\"");
    }

    @Test
    void separatesNumericAndStringDynamicFields() {
        String numQ = compiler.compile("age = 42", QueryScope.collection(APP_ID, "users"), 10, null)
                .solrQuery().getQuery();
        assertThat(numQ).contains("p.age_l:42").contains("p.age_d:42.0").doesNotContain("p.age_s");

        String strQ = compiler.compile("age = '42'", QueryScope.collection(APP_ID, "users"), 10, null)
                .solrQuery().getQuery();
        assertThat(strQ).contains("p.age_s:\"42\"").contains("p.age_ss:\"42\"").doesNotContain("p.age_l");
    }

    @Test
    void compilesDecimalRangesNotEqualsContainsAndWithinMetersToKm() {
        String decRange = compiler.compile("rating > 4.5", QueryScope.collection(APP_ID, "restaurants"), 10, null)
                .solrQuery().getQuery();
        assertThat(decRange)
                .contains("p.rating_d:{4.5 TO *}")
                .contains("p.rating_l:[5 TO *]");

        String neq = compiler.compile("cuisine != 'thai' and not open = false",
                QueryScope.collection(APP_ID, "restaurants"), 10, null).solrQuery().getQuery();
        assertThat(neq).contains("(*:* -((p.cuisine_s:\"thai\" OR p.cuisine_ss:\"thai\")))");
        assertThat(neq).contains("(*:* -((p.open_b:false OR p.open_bs:false)))");

        String wildContains = compiler.compile("name contains 'Thai*'",
                QueryScope.collection(APP_ID, "restaurants"), 10, null).solrQuery().getQuery();
        assertThat(wildContains).isEqualTo("(p.name_txt:thai* OR p.name_txts:thai*)");

        String phraseContains = compiler.compile("description contains 'spicy noodles'",
                QueryScope.collection(APP_ID, "restaurants"), 10, null).solrQuery().getQuery();
        assertThat(phraseContains).isEqualTo("(p.description_txt:\"spicy noodles\" OR p.description_txts:\"spicy noodles\")");

        String within = compiler.compile("location within 5000 of 35.77, -78.63",
                QueryScope.collection(APP_ID, "restaurants"), 10, null).solrQuery().getQuery();
        assertThat(within).isEqualTo("_query_:\"{!geofilt sfield=p.location_p pt=35.77,-78.63 d=5.0}\"");
    }

    @Test
    void compilesMultiSortWithIdTieBreakerAndRejectsInvalidLimits() {
        SolrQuery unhinted = compiler.compile(
                "rating >= 4.0 order by cuisine asc, rating desc",
                QueryScope.collection(APP_ID, "restaurants"),
                10,
                null).solrQuery();
        assertThat(unhinted.getSortField())
                .isEqualTo("p.cuisine_d asc,p.cuisine_l asc,p.cuisine_s asc,p.rating_d desc,p.rating_l desc,id asc");

        SolrQuery hinted = compiler.compile(
                "cuisine = 'thai' and rating >= 4.0 order by cuisine asc, rating desc",
                QueryScope.collection(APP_ID, "restaurants"),
                10,
                null).solrQuery();
        assertThat(hinted.getSortField())
                .isEqualTo("p.cuisine_s asc,p.rating_d desc,p.rating_l desc,id asc");

        assertThatThrownBy(() -> compiler.compile("", QueryScope.collection(APP_ID, "users"), 0, null))
                .isInstanceOf(BadRequestException.class);
        assertThatThrownBy(() -> compiler.compile("open > true", QueryScope.collection(APP_ID, "users"), 10, null))
                .isInstanceOf(BadRequestException.class);
    }
}
