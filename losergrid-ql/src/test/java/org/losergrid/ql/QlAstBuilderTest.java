package org.losergrid.ql;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.losergrid.core.exception.BadRequestException;
import org.losergrid.ql.ast.ComparisonOp;
import org.losergrid.ql.ast.QlExpr;
import org.losergrid.ql.ast.QlQuery;
import org.losergrid.ql.ast.QlSort;
import org.losergrid.ql.ast.QlValue;

class QlAstBuilderTest {

    @Test
    void respectsOperatorPrecedenceAndParentheses() {
        QlQuery q = QlParser.parseAst(
                "select name, address.city where not open = false or cuisine = 'thai' and rating >= 4.5");

        assertThat(q.selectFields()).containsExactly("name", "address.city");
        assertThat(q.where()).isInstanceOf(QlExpr.Or.class);

        QlExpr.Or or = (QlExpr.Or) q.where();
        assertThat(or.left()).isInstanceOf(QlExpr.Not.class);
        assertThat(or.right()).isInstanceOf(QlExpr.And.class);

        QlQuery parens = QlParser.parseAst(
                "select * where (open = true or cuisine = 'thai') and rating > -1.5");
        assertThat(parens.selectFields()).isEmpty();
        assertThat(parens.where()).isInstanceOf(QlExpr.And.class);
    }

    @Test
    void unescapesSingleQuotedStringsAndParsesLiterals() {
        UUID uid = UUID.fromString("a81b3e00-4b22-11f1-8a11-0242ac120002");
        QlQuery q = QlParser.parseAst(
                "name = 'O''Brien''s' and age eq 42 and owner = " + uid + " order by age desc, name");

        QlExpr.And outer = (QlExpr.And) q.where();
        QlExpr.And inner = (QlExpr.And) outer.left();
        QlExpr.Comparison nameCmp = (QlExpr.Comparison) inner.left();
        QlExpr.Comparison ageCmp = (QlExpr.Comparison) inner.right();
        QlExpr.Comparison ownerCmp = (QlExpr.Comparison) outer.right();

        assertThat(nameCmp.value()).isEqualTo(new QlValue.Str("O'Brien's"));
        assertThat(ageCmp.op()).isEqualTo(ComparisonOp.EQ);
        assertThat(ageCmp.value()).isEqualTo(new QlValue.Int(42L));
        assertThat(ownerCmp.value()).isEqualTo(new QlValue.UuidVal(uid));
        assertThat(q.orderBy()).containsExactly(
                new QlSort("age", QlSort.Direction.DESC),
                new QlSort("name", QlSort.Direction.ASC));
    }

    @Test
    void validatesWithinGeoCoordinates() {
        QlQuery valid = QlParser.parseAst("location within 5000 of 35.77, -78.63");
        assertThat(valid.where()).isEqualTo(new QlExpr.Within("location", 5000.0, 35.77, -78.63));

        assertThatThrownBy(() -> QlParser.parseAst("location within 500 of 91.0, 0"))
                .isInstanceOf(BadRequestException.class);
        assertThatThrownBy(() -> QlParser.parseAst("location within 500 of 0, -181.0"))
                .isInstanceOf(BadRequestException.class);
        assertThatThrownBy(() -> QlParser.parseAst("location within -10 of 0, 0"))
                .isInstanceOf(BadRequestException.class);
    }
}
