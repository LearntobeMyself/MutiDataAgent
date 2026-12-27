package com.mutidataagent.nl2sql.schema;

import com.mutidataagent.nl2sql.schema.OpenCatalogExporter.OpenCatalog;
import com.mutidataagent.nl2sql.schema.OpenCatalogExporter.OpenColumn;
import com.mutidataagent.nl2sql.schema.OpenCatalogExporter.OpenForeignKey;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class OpenCatalogMergerTest {

    @Test
    void keepsAliasesAndAddsMissingColumnsAndKeys() {
        SchemaDocument hand = new SchemaDocument(
                List.of(new TableDef(
                        "HumanResources.Employee",
                        "公司员工，不是客户",
                        List.of("员工", "雇员"),
                        List.of(new ColumnDef("JobTitle", "NVARCHAR", "员工岗位", List.of("员工岗位"))))),
                List.of(new RelationDef(
                        "HumanResources.Employee", "BusinessEntityID",
                        "Person.Person", "BusinessEntityID")));
        OpenCatalog open = new OpenCatalog(
                List.of(
                        new OpenColumn("HumanResources", "Employee", "BusinessEntityID", "integer", true),
                        new OpenColumn("HumanResources", "Employee", "JobTitle", "character varying", false),
                        new OpenColumn("Person", "Person", "LastName", "character varying", false)),
                List.of(
                        new OpenForeignKey(
                                "HumanResources", "Employee", "BusinessEntityID",
                                "Person", "Person", "BusinessEntityID"),
                        new OpenForeignKey(
                                "Person", "Person", "BusinessEntityID",
                                "Person", "BusinessEntity", "BusinessEntityID")));

        SchemaDocument merged = OpenCatalogMerger.merge(hand, open);

        TableDef employee = merged.tables().get(0);
        assertThat(employee.name()).isEqualTo("HumanResources.Employee");
        assertThat(employee.aliases()).containsExactly("员工", "雇员");
        assertThat(employee.columns()).containsExactly(
                new ColumnDef("BusinessEntityID", "integer", "BusinessEntityID", List.of()),
                new ColumnDef("JobTitle", "NVARCHAR", "员工岗位", List.of("员工岗位")));
        TableDef person = merged.tables().get(1);
        assertThat(person.aliases()).isEmpty();
        assertThat(person.columns().get(0).aliases()).isEmpty();
        assertThat(merged.relations()).containsExactly(
                new RelationDef(
                        "HumanResources.Employee", "BusinessEntityID",
                        "Person.Person", "BusinessEntityID"),
                new RelationDef(
                        "Person.Person", "BusinessEntityID",
                        "Person.BusinessEntity", "BusinessEntityID"));
    }

    @Test
    void rejectsAnIncompleteMerge() {
        assertThatThrownBy(() -> OpenCatalogMerger.merge(null, new OpenCatalog(List.of(), List.of())))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
