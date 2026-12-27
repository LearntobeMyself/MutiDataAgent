package com.mutidataagent.nl2sql.schema;

import com.mutidataagent.nl2sql.schema.OpenCatalogExporter.OpenCatalog;
import com.mutidataagent.nl2sql.schema.OpenCatalogExporter.OpenColumn;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.sql.Connection;
import java.sql.DriverManager;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class OpenCatalogExporterTest {

    private static final List<String> SCHEMAS = OpenCatalogExporter.ADVENTURE_SCHEMAS;

    @Test
    void schemaNameMustBeAnIdentifier() {
        assertThatThrownBy(() -> OpenCatalogExporter.requireSchemas(List.of()))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> OpenCatalogExporter.requireSchemas(List.of("Sales;drop")))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> OpenCatalogExporter.requireSchemas(List.of("public.sales")))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @Tag("integration")
    void exportsAdventureWorksColumnsAndKeys() throws Exception {
        try (Connection connection = DriverManager.getConnection(
                "jdbc:postgresql://localhost:5434/postgres?sslmode=disable&connectTimeout=3",
                "mda_read",
                "mda_read")) {
            OpenCatalog catalog = OpenCatalogExporter.read(connection, SCHEMAS);

            assertThat(catalog.tableCount()).isEqualTo(68);
            assertThat(catalog.columns()).hasSize(465);
            assertThat(catalog.primaryKeyCount()).isEqualTo(99);
            assertThat(catalog.foreignKeys()).hasSize(91);

            OpenColumn lastName = catalog.columns().stream()
                    .filter(column -> column.qualifiedTable().equals("Person.Person")
                            && column.name().equals("LastName"))
                    .findFirst()
                    .orElseThrow();
            assertThat(lastName.dataType()).isEqualTo("character varying");
            assertThat(lastName.primaryKey()).isFalse();

            OpenColumn employeeId = catalog.columns().stream()
                    .filter(column -> column.qualifiedTable().equals("HumanResources.Employee")
                            && column.name().equals("BusinessEntityID"))
                    .findFirst()
                    .orElseThrow();
            assertThat(employeeId.primaryKey()).isTrue();
            assertThat(employeeId.dataType()).isEqualTo("integer");
            assertThat(catalog.hasColumn("HumanResources", "Employee", "LastName")).isFalse();
            assertThat(catalog.hasForeignKey(
                    "HumanResources", "Employee", "BusinessEntityID",
                    "Person", "Person", "BusinessEntityID")).isTrue();

            assertThat(catalog.hasColumn("Sales", "Customer", "CustomerID")).isTrue();
            assertThat(catalog.hasColumn("Purchasing", "PurchaseOrderHeader", "TotalDue")).isTrue();
            assertThat(catalog.hasColumn("Production", "ProductInventory", "Quantity")).isTrue();
            assertThat(catalog.columns().stream().map(OpenColumn::schema).distinct())
                    .containsExactlyInAnyOrderElementsOf(SCHEMAS);

            SchemaCatalog hand = SchemaCatalog.fromClasspath("/schema/adventureworks-schema.json");
            SchemaDocument merged = OpenCatalogMerger.merge(
                    new SchemaDocument(hand.tables(), hand.relations()), catalog);
            assertThat(merged.tables()).hasSize(68);
            assertThat(merged.tables().stream().mapToInt(table -> table.columns().size()).sum()).isEqualTo(465);
            assertThat(merged.relations()).hasSize(92);
            assertThat(merged.relations()).anyMatch(relation ->
                    relation.fromTable().equals("Sales.SalesOrderDetail")
                            && relation.fromColumn().equals("ProductID")
                            && relation.toTable().equals("Production.Product")
                            && relation.toColumn().equals("ProductID"));
            TableDef employee = merged.tables().stream()
                    .filter(table -> table.name().equals("HumanResources.Employee"))
                    .findFirst()
                    .orElseThrow();
            assertThat(employee.aliases()).contains("员工");
            assertThat(employee.columns()).anyMatch(column ->
                    column.name().equals("BusinessEntityID") && column.dataType().equals("integer"));
            assertThat(employee.columns()).anyMatch(column ->
                    column.name().equals("JobTitle") && column.aliases().contains("员工岗位"));
            TableDef person = merged.tables().stream()
                    .filter(table -> table.name().equals("Person.Person"))
                    .findFirst()
                    .orElseThrow();
            assertThat(person.columns()).anyMatch(column ->
                    column.name().equals("LastName")
                            && column.dataType().equals("NVARCHAR")
                            && column.aliases().contains("人员姓"));

            SchemaLinker linker = new SchemaLinker(new SchemaCatalog(merged));
            assertThat(linker.link("每个客户有多少张订单？").tables())
                    .contains("Sales.Customer", "Sales.SalesOrderHeader");
            assertThat(linker.link("采购订单有多少？").tables())
                    .contains("Purchasing.PurchaseOrderHeader")
                    .doesNotContain("Sales.SalesOrderHeader");
            assertThat(linker.link("公司员工一共有多少位？").schemaText())
                    .contains("BusinessEntityID")
                    .contains("员工岗位");
        }
    }
}
