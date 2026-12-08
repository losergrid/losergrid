package org.losergrid.ql;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.losergrid.ql.grammar.UsergridQLParser;
import org.junit.jupiter.api.Test;

class QlParserTest {

    @ParameterizedTest
    @ValueSource(strings = {
        "select * where cuisine = 'thai' and rating >= 4.5 order by rating desc",
        "select * where location within 5000 of 35.77, -78.63",
        "SELECT * WHERE name contains 'thai*'",
        "city = 'Munich'",
        "select name, address.city where not (open = false or age lt 21)",
        "select * where owner = a81b3e00-4b22-11f1-8a11-0242ac120002",
        "select * order by created desc, name asc",
        "",
    })
    void parsesValidQueries(String ql) {
        assertThat(QlParser.parse(ql)).isNotNull();
    }

    @Test
    void exposesOrderBy() {
        UsergridQLParser.QueryContext q = QlParser.parse("select * where a = 1 order by rating desc");
        assertThat(q.orderByClause().sortSpec(0).property().getText()).isEqualTo("rating");
        assertThat(q.orderByClause().sortSpec(0).DESC()).isNotNull();
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "select * where",
        "select * where rating >= ",
        "select * where name contains 42",
        "select * where a = 'unterminated",
    })
    void rejectsInvalidQueries(String ql) {
        assertThatThrownBy(() -> QlParser.parse(ql)).isInstanceOf(QlSyntaxException.class);
    }
}
