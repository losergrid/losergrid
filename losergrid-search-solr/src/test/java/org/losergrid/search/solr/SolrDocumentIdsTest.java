package org.losergrid.search.solr;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.UUID;
import org.junit.jupiter.api.Test;

class SolrDocumentIdsTest {

    private static final UUID APP = UUID.fromString("7f9c2a10-4b21-11f1-8a11-0242ac120002");
    private static final UUID ENTITY = UUID.fromString("a81b3e00-4b22-11f1-8a11-0242ac120002");

    @Test
    void buildsCompositeIds() {
        assertThat(SolrDocumentIds.of(APP, ENTITY))
                .isEqualTo("7f9c2a10-4b21-11f1-8a11-0242ac120002!a81b3e00-4b22-11f1-8a11-0242ac120002");
    }

    @Test
    void routeIsIdPrefix() {
        assertThat(SolrDocumentIds.of(APP, ENTITY)).startsWith(SolrDocumentIds.route(APP));
    }
}
