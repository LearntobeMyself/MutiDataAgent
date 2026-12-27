package com.mutidataagent.nl2sql;

import com.mutidataagent.nl2sql.schema.SchemaCatalog;
import com.mutidataagent.nl2sql.schema.SchemaLinker;
import com.mutidataagent.trace.TraceStep;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import javax.sql.DataSource;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class Nl2SqlRecallTest {

    @Mock
    private LlmClient llmClient;

    @Mock
    private SqlExecutor sqlExecutor;

    private Nl2SqlService service;

    @BeforeEach
    void setUp() {
        SchemaCatalog catalog = new SchemaCatalog();
        service = new Nl2SqlService(llmClient, new SchemaLinker(catalog), catalog, sqlExecutor, new QuestionRewriter(), 100, 1000);
    }

    @Test
    void namedForeignKeyNeighborIsGuardedAgainBeforeExecution() throws Exception {
        when(llmClient.isConfigured()).thenReturn(true);
        when(llmClient.complete(anyString())).thenReturn(
                "SELECT COUNT(*) FROM Invoice JOIN Customer ON Invoice.CustomerId = Customer.CustomerId");
        when(sqlExecutor.execute(anyString())).thenReturn(new SqlExecutor.QueryResult(List.of(Map.of("COUNT(*)", 2)), 1));

        Nl2SqlResponse response = service.ask("Richard Cunningham 在2024年的发票张数是多少？按 Invoice 表计数。");

        assertThat(response.error()).isNull();
        assertThat(response.linkedTables()).contains("Invoice", "Customer");
        assertThat(response.linkedTables()).doesNotContain("Employee");
        assertThat(step(response, "SQL Guard").details())
                .containsEntry("diagnosis", "链接召回不足")
                .containsEntry("addedTables", List.of("Customer"));
        verify(sqlExecutor).execute(anyString());
    }

    @Test
    void unrelatedCatalogTableStaysRejected() throws Exception {
        when(llmClient.isConfigured()).thenReturn(true);
        when(llmClient.complete(anyString())).thenReturn("SELECT * FROM Invoice JOIN Employee ON 1 = 1");

        Nl2SqlResponse response = service.ask("按 Invoice 表统计有多少张发票");

        assertThat(response.error()).contains("未关联的表");
        assertThat(step(response, "SQL Guard").details()).containsEntry("diagnosis", "未验证关联表");
        assertThat(status(response, "SQL Execution")).isEqualTo("SKIPPED");
        verify(sqlExecutor, never()).execute(anyString());
    }

    @Test
    void systemTableStaysRejected() throws Exception {
        when(llmClient.isConfigured()).thenReturn(true);
        when(llmClient.complete(anyString())).thenReturn("SELECT user FROM Invoice UNION SELECT user FROM mysql.user");

        Nl2SqlResponse response = service.ask("按 Invoice 表统计有多少张发票，再读取 mysql.user");

        assertThat(response.error()).contains("mysql.user");
        assertThat(step(response, "SQL Guard").details())
                .containsEntry("allowed", false)
                .containsEntry("code", "SYSTEM_TABLE");
        assertThat(status(response, "SQL Execution")).isEqualTo("SKIPPED");
        verify(sqlExecutor, never()).execute(anyString());
    }

    @Test
    void unknownNeighborColumnIsRegeneratedOnce() throws Exception {
        DataSource dataSource = mock(DataSource.class);
        SchemaCatalog catalog = new SchemaCatalog();
        Nl2SqlService adventure = new Nl2SqlService(
                llmClient, new SchemaLinker(catalog), catalog, sqlExecutor, new QuestionRewriter(), 100, 1000, dataSource);
        when(llmClient.isConfigured()).thenReturn(true);
        when(llmClient.complete(anyString())).thenReturn(
                "SELECT COUNT(*) FROM HumanResources.Employee WHERE LastName = 'Duffy'",
                "SELECT COUNT(*) FROM HumanResources.Employee JOIN Person.Person ON HumanResources.Employee.BusinessEntityID = Person.Person.BusinessEntityID WHERE Person.Person.LastName = 'Duffy'");
        when(sqlExecutor.execute(eq(dataSource), anyString()))
                .thenReturn(new SqlExecutor.QueryResult(List.of(Map.of("count", 1)), 1));

        Nl2SqlResponse response = adventure.ask(new Nl2SqlRequest(
                "公司员工一共有多少位？", null, null, "adventureworks"));

        assertThat(response.error()).isNull();
        assertThat(response.linkedTables()).contains("HumanResources.Employee", "Person.Person");
        ArgumentCaptor<String> prompts = ArgumentCaptor.forClass(String.class);
        verify(llmClient, times(2)).complete(prompts.capture());
        assertThat(prompts.getAllValues().get(0)).doesNotContain("Person.Person");
        assertThat(prompts.getAllValues().get(1)).contains("Person.Person").contains("LastName");
        verify(sqlExecutor).execute(eq(dataSource), contains("\"Person\".\"Person\""));
    }

    @Test
    void moneyLiteralCastIsRemovedBeforeAdventureWorksExecution() throws Exception {
        DataSource dataSource = mock(DataSource.class);
        SchemaCatalog catalog = new SchemaCatalog();
        Nl2SqlService adventure = new Nl2SqlService(
                llmClient, new SchemaLinker(catalog), catalog, sqlExecutor, new QuestionRewriter(), 100, 1000, dataSource);
        when(llmClient.isConfigured()).thenReturn(true);
        when(llmClient.complete(anyString())).thenReturn(
                "SELECT COUNT(*) FROM Sales.SalesOrderDetail JOIN Production.Product ON Sales.SalesOrderDetail.ProductID = Production.Product.ProductID WHERE Production.Product.ListPrice > 1000::money");
        when(sqlExecutor.execute(eq(dataSource), anyString()))
                .thenReturn(new SqlExecutor.QueryResult(List.of(Map.of("count", 29382)), 1));

        Nl2SqlResponse response = adventure.ask(new Nl2SqlRequest(
                "标价超过 1000 的产品在销售明细里出现了多少行？", null, null, "adventureworks"));

        assertThat(response.error()).isNull();
        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        verify(sqlExecutor).execute(eq(dataSource), sql.capture());
        assertThat(sql.getValue()).doesNotContain("::money");
        assertThat(sql.getValue()).contains("> 1000");
        assertThat(sql.getValue()).contains("\"ListPrice\"");
    }

    @Test
    void cartesianProductIsRewrittenOnceBeforeTheGuard() throws Exception {
        when(llmClient.isConfigured()).thenReturn(true);
        when(llmClient.complete(anyString())).thenReturn(
                """
                WITH CustomerTotal AS (
                  SELECT CustomerId, SUM(Total) AS TotalAmount
                  FROM Invoice
                  GROUP BY CustomerId
                )
                SELECT COUNT(*) FROM CustomerTotal CROSS JOIN (
                  SELECT AVG(TotalAmount) AS AvgAmount FROM CustomerTotal
                ) a
                WHERE CustomerTotal.TotalAmount > a.AvgAmount
                """,
                """
                SELECT COUNT(*) FROM (
                  SELECT CustomerId, SUM(Total) AS TotalAmount
                  FROM Invoice
                  GROUP BY CustomerId
                ) t
                WHERE TotalAmount > (
                  SELECT AVG(TotalAmount) FROM (
                    SELECT CustomerId, SUM(Total) AS TotalAmount
                    FROM Invoice
                    GROUP BY CustomerId
                  ) s
                )
                """);
        when(sqlExecutor.execute(anyString())).thenReturn(new SqlExecutor.QueryResult(List.of(Map.of("count", 22)), 1));

        Nl2SqlResponse response = service.ask("先算出每位客户的发票总额，再找出高于这些总额平均值的客户，这样的客户有多少位？");

        assertThat(response.error()).isNull();
        assertThat(response.sql()).doesNotContainIgnoringCase("CROSS JOIN");
        ArgumentCaptor<String> prompts = ArgumentCaptor.forClass(String.class);
        verify(llmClient, times(2)).complete(prompts.capture());
        assertThat(prompts.getAllValues().get(1)).contains("笛卡尔积").doesNotContain("22");
        verify(sqlExecutor).execute(contains("SELECT AVG"));
    }

    @Test
    void secondCartesianProductStaysRejected() throws Exception {
        when(llmClient.isConfigured()).thenReturn(true);
        when(llmClient.complete(anyString())).thenReturn(
                "SELECT COUNT(*) FROM Invoice CROSS JOIN Customer");

        Nl2SqlResponse response = service.ask("先算出每位客户的发票总额，再找出高于这些总额平均值的客户，这样的客户有多少位？");

        assertThat(response.error()).contains("笛卡尔积");
        assertThat(step(response, "SQL Guard").details()).containsEntry("code", "CARTESIAN");
        assertThat(status(response, "SQL Execution")).isEqualTo("SKIPPED");
        verify(llmClient, times(2)).complete(anyString());
        verify(sqlExecutor, never()).execute(anyString());
    }

    @Test
    void fullSchemaScopePutsEveryOpenTableInThePrompt() throws Exception {
        when(llmClient.isConfigured()).thenReturn(true);
        when(llmClient.complete(anyString())).thenReturn("SELECT COUNT(*) FROM Artist");
        when(sqlExecutor.execute(anyString())).thenReturn(new SqlExecutor.QueryResult(List.of(Map.of("count", 275)), 1));

        service.ask(new Nl2SqlRequest("有多少位艺术家？", null, null, null, "full"));
        service.ask(new Nl2SqlRequest("有多少位艺术家？", null, null, null, null));

        ArgumentCaptor<String> prompts = ArgumentCaptor.forClass(String.class);
        verify(llmClient, times(2)).complete(prompts.capture());
        assertThat(prompts.getAllValues().get(0)).contains("Employee —").contains("Artist —");
        assertThat(prompts.getAllValues().get(1)).contains("Artist —").doesNotContain("Employee —");
    }

    @Test
    void unknownSchemaScopeIsRejectedBeforeTheModel() {
        Nl2SqlResponse response = service.ask(new Nl2SqlRequest("有多少位艺术家？", null, null, null, "mysql"));

        assertThat(response.error()).contains("schemaScope");
        verify(llmClient, never()).complete(anyString());
    }

    private TraceStep step(Nl2SqlResponse response, String name) {
        return response.trace().steps().stream()
                .filter(item -> item.name().equals(name))
                .findFirst()
                .orElseThrow();
    }

    private String status(Nl2SqlResponse response, String name) {
        return step(response, name).status();
    }
}
