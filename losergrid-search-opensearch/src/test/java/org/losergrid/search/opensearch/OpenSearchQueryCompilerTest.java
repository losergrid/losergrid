package org.losergrid.search.opensearch;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.losergrid.core.exception.BadRequestException;
import org.losergrid.ql.QueryScope;

class OpenSearchQueryCompilerTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final UUID APP_ID = UUID.fromString("7f9c2a10-4b21-11f1-8a11-0242ac120002");
    private static final UUID USER_ID = UUID.fromString("a81b3e00-4b22-11f1-8a11-0242ac120002");
    private final OpenSearchQueryCompiler compiler = new OpenSearchQueryCompiler(MAPPER);

    @Test
    void injectsCollectionOutgoingAndIncomingScopes() {
        ObjectNode col = compiler.compile("cuisine = 'Thai'", QueryScope.collection(APP_ID, "restaurants"), 20);
        assertThat(col.get("size").asInt()).isEqualTo(20);
        assertThat(col.path("query").path("bool").path("filter").toString())
                .contains("\"app_id_s\":\"" + APP_ID + "\"")
                .contains("\"col_s\":\"restaurants\"");

        ObjectNode out = compiler.compile("", QueryScope.outgoingEdges(APP_ID, USER_ID, "following"), 10);
        assertThat(out.path("query").path("bool").path("filter").toString())
                .contains("\"edges_in_ss\":\"following:" + USER_ID + "\"");

        ObjectNode in = compiler.compile("", QueryScope.incomingEdges(APP_ID, USER_ID, "likes"), 10);
        assertThat(in.path("query").path("bool").path("filter").toString())
                .contains("\"edges_out_ss\":\"likes:" + USER_ID + "\"");
    }

    @Test
    void compilesGeoDistanceContainsWildcardAndNumericRanges() {
        ObjectNode geo = compiler.compile("location within 5000 of 35.77, -78.63",
                QueryScope.collection(APP_ID, "restaurants"), 10);
        String geoJson = geo.path("query").path("bool").path("must").toString();
        assertThat(geoJson).contains("\"geo_distance\"").contains("\"distance\":\"5000.0m\"")
                .contains("\"ignore_unmapped\":true")
                .contains("\"p.location_p\"").contains("\"lat\":35.77").contains("\"lon\":-78.63");

        ObjectNode wild = compiler.compile("name contains 'Thai*'",
                QueryScope.collection(APP_ID, "restaurants"), 10);
        String wildJson = wild.path("query").path("bool").path("must").toString();
        assertThat(wildJson).contains("\"wildcard\"").contains("\"p.name_txt\"").contains("\"value\":\"thai*\"");

        ObjectNode phrase = compiler.compile("description contains 'spicy noodles'",
                QueryScope.collection(APP_ID, "restaurants"), 10);
        assertThat(phrase.path("query").path("bool").path("must").toString())
                .contains("\"match_phrase\"").contains("\"p.description_txt\":\"spicy noodles\"");

        ObjectNode decRange = compiler.compile("rating > 4.5",
                QueryScope.collection(APP_ID, "restaurants"), 10);
        String rangeJson = decRange.path("query").path("bool").path("must").toString();
        assertThat(rangeJson).contains("\"p.rating_d\":{\"gt\":4.5}").contains("\"p.rating_l\":{\"gte\":5}");
    }

    @Test
    void attachesUnmappedTypeOnDynamicSortsAndRejectsInvalidInputs() {
        ObjectNode sorted = compiler.compile("rating >= 4.0 order by cuisine asc, rating desc",
                QueryScope.collection(APP_ID, "restaurants"), 10);
        String sortJson = sorted.path("sort").toString();
        assertThat(sortJson)
                .contains("\"p.cuisine_d\":{\"order\":\"asc\",\"unmapped_type\":\"double\"}")
                .contains("\"p.cuisine_s\":{\"order\":\"asc\",\"unmapped_type\":\"keyword\"}")
                .contains("\"p.rating_d\":{\"order\":\"desc\",\"unmapped_type\":\"double\"}")
                .contains("\"id\":{\"order\":\"asc\"}");

        assertThatThrownBy(() -> compiler.compile("", QueryScope.collection(APP_ID, "users"), 0))
                .isInstanceOf(BadRequestException.class);
        assertThatThrownBy(() -> compiler.compile("open > true", QueryScope.collection(APP_ID, "users"), 10))
                .isInstanceOf(BadRequestException.class);
    }
}
