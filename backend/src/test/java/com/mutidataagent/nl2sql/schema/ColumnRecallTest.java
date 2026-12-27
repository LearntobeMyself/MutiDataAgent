package com.mutidataagent.nl2sql.schema;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

class ColumnRecallTest {

    private final SchemaCatalog catalog = SchemaCatalog.fromClasspath("/schema/adventureworks-schema.json");

    @Test
    void lastNameOnEmployeeRecallsPerson() {
        List<String> added = ColumnRecall.neighborTables(
                "SELECT COUNT(*) FROM HumanResources.Employee WHERE LastName = 'Duffy'",
                Set.of("HumanResources.Employee"),
                catalog);

        assertThat(added).containsExactly("Person.Person");
    }

    @Test
    void columnInsideAStringLiteralDoesNotRecall() {
        List<String> added = ColumnRecall.neighborTables(
                "SELECT COUNT(*) FROM HumanResources.Employee WHERE JobTitle = 'LastName'",
                Set.of("HumanResources.Employee"),
                catalog);

        assertThat(added).isEmpty();
    }

    @Test
    void knownColumnDoesNotRecallANeighbor() {
        List<String> added = ColumnRecall.neighborTables(
                "SELECT COUNT(*) FROM Production.Product WHERE ListPrice > 1000",
                Set.of("Production.Product", "Sales.SalesOrderDetail"),
                catalog);

        assertThat(added).isEmpty();
    }
}
