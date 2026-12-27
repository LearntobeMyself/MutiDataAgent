package com.mutidataagent.nl2sql;

import com.mutidataagent.nl2sql.schema.SchemaCatalog;
import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

class SchemaTableQuoterTest {

    private final SchemaCatalog catalog = SchemaCatalog.fromClasspath("/schema/adventureworks-schema.json");

    @Test
    void quotesMixedCaseColumnsWithoutTouchingStringLiterals() {
        String sql = """
                SELECT COUNT(*) FROM Sales.SalesOrderDetail
                JOIN Production.Product ON Sales.SalesOrderDetail.ProductID = Production.Product.ProductID
                WHERE Production.Product.Name = 'Mountain-100 Black, 38'""";
        String quoted = SchemaTableQuoter.quote(sql, Set.of(
                "Sales.SalesOrderDetail", "Production.Product"), catalog);

        assertThat(quoted).contains("\"Sales\".\"SalesOrderDetail\"");
        assertThat(quoted).contains("\"Production\".\"Product\"");
        assertThat(quoted).contains("\"ProductID\"");
        assertThat(quoted).contains("\"Name\"");
        assertThat(quoted).contains("'Mountain-100 Black, 38'");
        assertThat(quoted).doesNotContain(".ProductID");
    }

    @Test
    void quotesJoinColumnsTheCatalogDidNotListOnEveryTable() {
        String sql = """
                SELECT st.Name, soh.TaxAmt
                FROM Sales.SalesOrderHeader soh
                JOIN Sales.SalesTerritory st ON soh.TerritoryID = st.TerritoryID
                WHERE st.Name = 'Australia'""";
        String quoted = SchemaTableQuoter.quote(sql, Set.of(
                "Sales.SalesOrderHeader", "Sales.SalesTerritory"), catalog);

        assertThat(quoted).contains("soh.\"TerritoryID\"");
        assertThat(quoted).contains("st.\"TerritoryID\"");
        assertThat(quoted).contains("\"TaxAmt\"");
        assertThat(quoted).contains("'Australia'");
        assertThat(quoted).contains("SELECT");
        assertThat(quoted).doesNotContain("SELECT \"");
    }

    @Test
    void chinookDoesNotQuoteAnAdventureWorksColumn() {
        String quoted = SchemaTableQuoter.quote(
                "SELECT TerritoryID FROM Invoice",
                Set.of("Invoice"),
                new com.mutidataagent.nl2sql.schema.SchemaCatalog());
        assertThat(quoted).contains("TerritoryID");
        assertThat(quoted).doesNotContain("\"TerritoryID\"");
    }
}
