package com.mutidataagent.nl2sql.schema;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.mutidataagent.nl2sql.LlmClient;
import com.mutidataagent.nl2sql.Nl2SqlResponse;
import com.mutidataagent.nl2sql.Nl2SqlService;
import com.mutidataagent.nl2sql.QuestionRewriter;
import com.mutidataagent.nl2sql.SqlExecutor;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import javax.sql.DataSource;
import java.io.InputStream;
import java.sql.Connection;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;

/**
 * The nursery catalog goes through Nl2SqlService: link, the shared SQL prompt,
 * guard, then execution. The stand-in model may answer only after that prompt
 * already contains the linked schema.
 */
@ExtendWith(MockitoExtension.class)
class UnknownDomainServiceTest {

    @Mock
    private LlmClient llmClient;

    private Nl2SqlService service;

    @BeforeEach
    void setUp() throws Exception {
        SchemaDocument document;
        try (InputStream input = UnknownDomainServiceTest.class.getResourceAsStream(
                "/schema/unknown-domain-schema.json")) {
            assertThat(input).isNotNull();
            document = new ObjectMapper().readValue(input, SchemaDocument.class);
        }
        SchemaCatalog catalog = new SchemaCatalog(document);
        DataSource dataSource = nurseryDatabase("nursery-service-" + java.util.UUID.randomUUID());
        try (Connection connection = dataSource.getConnection();
             Statement statement = connection.createStatement()) {
            statement.execute("CREATE TABLE Greenhouse (GreenhouseId INT PRIMARY KEY, Name VARCHAR(100))");
            statement.execute("CREATE TABLE Batch (BatchId INT PRIMARY KEY, GreenhouseId INT)");
            statement.execute("CREATE TABLE Seedling (SeedlingId INT PRIMARY KEY, BatchId INT)");
            statement.execute("INSERT INTO Greenhouse (GreenhouseId, Name) VALUES (1, '东棚'), (2, '西棚')");
            statement.execute("INSERT INTO Batch (BatchId, GreenhouseId) VALUES (1, 1), (2, 1)");
            statement.execute("INSERT INTO Seedling (SeedlingId, BatchId) VALUES (1, 1), (2, 1), (3, 2)");
        }
        service = new Nl2SqlService(
                llmClient,
                new SchemaLinker(catalog),
                catalog,
                new SqlExecutor(dataSource, 10, 1000),
                new QuestionRewriter(),
                100,
                1000);
        when(llmClient.isConfigured()).thenReturn(true);
        when(llmClient.complete(anyString())).thenAnswer(invocation -> sqlFromPrompt(invocation.getArgument(0)));
    }

    @Test
    void greenhouseQuestionUsesTheSharedPromptAndExecutes() {
        Nl2SqlResponse response = service.ask("有多少座温室？");

        assertThat(response.clarification()).isNull();
        assertThat(response.error()).isNull();
        assertThat(response.linkedTables()).containsExactly("Greenhouse");
        assertThat(response.sql()).contains("FROM Greenhouse");
        assertThat(response.rowCount()).isEqualTo(1);
        assertThat(numbers(response).getFirst()).isEqualTo(2L);
    }

    @Test
    void seedlingQuestionUsesTheLinkedRelationAndExecutes() {
        Nl2SqlResponse response = service.ask("每个育苗批次有多少株幼苗？");

        assertThat(response.clarification()).isNull();
        assertThat(response.error()).isNull();
        assertThat(response.linkedTables()).containsExactlyInAnyOrder("Batch", "Seedling");
        assertThat(response.sql()).contains("Seedling.BatchId = Batch.BatchId");
        assertThat(response.sql()).doesNotContain("Greenhouse");
        assertThat(response.rowCount()).isEqualTo(2);
        assertThat(numbers(response)).containsExactly(1L, 2L, 2L, 1L);
    }

    private static String sqlFromPrompt(String prompt) {
        int rules = prompt.indexOf("Rules:");
        assertThat(rules).isGreaterThan(0);
        String schema = prompt.substring(0, rules);
        assertThat(schema).doesNotContain("Album");
        assertThat(prompt).contains("Use ONLY the following schema");
        if (prompt.contains("每个育苗批次有多少株幼苗？")) {
            assertThat(prompt).contains("Seedling.BatchId = Batch.BatchId");
            return """
                    SELECT Batch.BatchId AS batchId, COUNT(*) AS c
                    FROM Seedling JOIN Batch ON Seedling.BatchId = Batch.BatchId
                    GROUP BY Batch.BatchId ORDER BY Batch.BatchId
                    """;
        }
        assertThat(prompt).contains("有多少座温室？");
        assertThat(prompt).contains("Greenhouse");
        assertThat(prompt).doesNotContain("Seedling");
        return "SELECT COUNT(*) AS c FROM Greenhouse";
    }

    private static List<Long> numbers(Nl2SqlResponse response) {
        List<Long> values = new ArrayList<>();
        for (var row : response.rows()) {
            for (Object value : row.values()) {
                if (value instanceof Number number) {
                    values.add(number.longValue());
                }
            }
        }
        return values;
    }

    private static DataSource nurseryDatabase(String name) {
        DriverManagerDataSource dataSource = new DriverManagerDataSource();
        dataSource.setDriverClassName("org.h2.Driver");
        dataSource.setUrl("jdbc:h2:mem:" + name + ";DB_CLOSE_DELAY=-1;MODE=MySQL");
        dataSource.setUsername("sa");
        dataSource.setPassword("");
        return dataSource;
    }
}
