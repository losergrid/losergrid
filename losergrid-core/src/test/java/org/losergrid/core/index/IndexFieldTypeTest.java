package org.losergrid.core.index;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

class IndexFieldTypeTest {

    @Test
    void buildsSingleValuedFieldNames() {
        assertThat(IndexFieldType.STRING.fieldName("address.city", false)).isEqualTo("p.address.city_s");
        assertThat(IndexFieldType.DOUBLE.fieldName("rating", false)).isEqualTo("p.rating_d");
        assertThat(IndexFieldType.GEO_POINT.fieldName("location", false)).isEqualTo("p.location_p");
    }

    @Test
    void buildsMultiValuedFieldNames() {
        assertThat(IndexFieldType.STRING.fieldName("tags", true)).isEqualTo("p.tags_ss");
        assertThat(IndexFieldType.TEXT.fieldName("tags", true)).isEqualTo("p.tags_txts");
    }

    @Test
    void rejectsMultiValuedGeoAndDates() {
        assertThatThrownBy(() -> IndexFieldType.GEO_POINT.fieldName("location", true))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> IndexFieldType.DATE.fieldName("when", true))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void rejectsBlankPaths() {
        assertThatThrownBy(() -> IndexFieldType.LONG.fieldName(" ", false))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
