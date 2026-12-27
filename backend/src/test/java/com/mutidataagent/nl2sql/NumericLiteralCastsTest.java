package com.mutidataagent.nl2sql;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class NumericLiteralCastsTest {

    @Test
    void dropsMoneyCastOnANumericLiteral() {
        String sql = "SELECT COUNT(*) FROM Production.Product WHERE ListPrice > 1000::money";

        assertThat(NumericLiteralCasts.dropMoney(sql)).isEqualTo(
                "SELECT COUNT(*) FROM Production.Product WHERE ListPrice > 1000");
    }

    @Test
    void keepsMoneyCastWrittenInsideAString() {
        String sql = "SELECT Name FROM Production.Product WHERE Name = '1000::money'";

        assertThat(NumericLiteralCasts.dropMoney(sql)).isEqualTo(sql);
    }
}
