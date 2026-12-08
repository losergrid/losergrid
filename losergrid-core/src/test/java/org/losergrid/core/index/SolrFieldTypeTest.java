package org.losergrid.core.index;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

class SolrFieldTypeTest {

    @Test
    void buildsSingleValuedFieldNames() {
        assertThat(SolrFieldType.STRING.fieldName("address.city", false)).isEqualTo("p.address.city_s");
        assertThat(SolrFieldType.DOUBLE.fieldName("rating", false)).isEqualTo("p.rating_d");
        assertThat(SolrFieldType.GEO_POINT.fieldName("location", false)).isEqualTo("p.location_p");
    }

    @Test
    void buildsMultiValuedFieldNames() {
        assertThat(SolrFieldType.STRING.fieldName("tags", true)).isEqualTo("p.tags_ss");
        assertThat(SolrFieldType.TEXT.fieldName("tags", true)).isEqualTo("p.tags_txts");
    }

    @Test
    void rejectsMultiValuedGeoAndDates() {
        assertThatThrownBy(() -> SolrFieldType.GEO_POINT.fieldName("location", true))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> SolrFieldType.DATE.fieldName("when", true))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void rejectsBlankPaths() {
        assertThatThrownBy(() -> SolrFieldType.LONG.fieldName(" ", false))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
