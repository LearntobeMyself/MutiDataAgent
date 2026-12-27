package com.mutidataagent.nl2sql.schema;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.mutidataagent.config.SecurityConfig;
import com.mutidataagent.controller.Nl2SqlController;
import com.mutidataagent.nl2sql.LlmClient;
import com.mutidataagent.nl2sql.Nl2SqlService;
import com.mutidataagent.nl2sql.QuestionRewriter;
import com.mutidataagent.nl2sql.SqlExecutor;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import javax.sql.DataSource;
import java.io.InputStream;
import java.sql.Connection;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * POST /api/nl2sql selects a registered metadata catalog by name.
 * The default catalog stays Chinook. The stand-in model may answer only after
 * the linked schema is already in the prompt.
 */
@WebMvcTest(controllers = Nl2SqlController.class)
@Import({SecurityConfig.class, UnknownDomainApiTest.NurseryCatalog.class})
@TestPropertySource(properties = {
        "app.auth.token=user-tok",
        "app.auth.admin-token=admin-tok"
})
class UnknownDomainApiTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private LlmClient llmClient;

    @BeforeEach
    void standInAnswersOnlyAfterTheLinkedSchema() {
        when(llmClient.isConfigured()).thenReturn(true);
        when(llmClient.complete(anyString())).thenAnswer(invocation -> sqlFromPrompt(invocation.getArgument(0)));
    }

    @Test
    void greenhouseQuestionGoesThroughTheApi() throws Exception {
        JsonNode body = postQuestion("有多少座温室？", "Unknown-Domain");

        assertThat(body.get("success").asBoolean()).isTrue();
        JsonNode data = body.get("data");
        assertThat(data.get("linkedTables")).extracting(JsonNode::asText).containsExactly("Greenhouse");
        assertThat(data.get("sql").asText()).contains("FROM Greenhouse").doesNotContainIgnoringCase("LIMIT 100").doesNotContain("\"");
        assertThat(data.get("rowCount").asInt()).isEqualTo(1);
        assertThat(numbers(data.get("rows"))).contains(2L);
        assertThat(data.get("error").isNull()).isTrue();
    }

    @Test
    void seedlingQuestionGoesThroughTheApi() throws Exception {
        JsonNode body = postQuestion("每个育苗批次有多少株幼苗？", "unknown-domain");

        assertThat(body.get("success").asBoolean()).isTrue();
        JsonNode data = body.get("data");
        assertThat(data.get("linkedTables")).extracting(JsonNode::asText)
                .containsExactlyInAnyOrder("Batch", "Seedling");
        assertThat(data.get("sql").asText()).contains("Seedling.BatchId = Batch.BatchId").contains("LIMIT 1000");
        assertThat(data.get("sql").asText()).doesNotContain("Greenhouse");
        assertThat(data.get("rowCount").asInt()).isEqualTo(2);
        assertThat(numbers(data.get("rows"))).containsExactly(1L, 2L, 2L, 1L);
        assertThat(data.get("error").isNull()).isTrue();
    }

    @Test
    void unregisteredWordDoesNotCallTheModel() throws Exception {
        clearInvocations(llmClient);
        JsonNode body = postQuestion("有多少艘渔船？", "unknown-domain");

        assertThat(body.get("success").asBoolean()).isFalse();
        JsonNode data = body.get("data");
        assertThat(data.get("linkedTables")).isEmpty();
        assertThat(data.get("sql").asText()).isEmpty();
        assertThat(data.get("rowCount").asInt()).isZero();
        assertThat(data.get("error").asText()).isNotBlank();
        verify(llmClient, never()).complete(anyString());
    }

    @Test
    void omittedCatalogStaysOnChinook() throws Exception {
        clearInvocations(llmClient);
        JsonNode body = postQuestion("有多少座温室？", null);

        assertThat(body.get("success").asBoolean()).isFalse();
        JsonNode data = body.get("data");
        assertThat(data.get("linkedTables")).isEmpty();
        assertThat(data.get("sql").asText()).isEmpty();
        assertThat(data.get("error").asText()).doesNotContain("未知目录");
        verify(llmClient, never()).complete(anyString());
    }

    @Test
    void unknownCatalogDoesNotCallTheModel() throws Exception {
        clearInvocations(llmClient);
        JsonNode body = postQuestion("有多少座温室？", "missing-domain");

        assertThat(body.get("success").asBoolean()).isFalse();
        JsonNode data = body.get("data");
        assertThat(data.get("linkedTables")).isEmpty();
        assertThat(data.get("sql").asText()).isEmpty();
        assertThat(data.get("error").asText()).isEqualTo("未知目录");
        verify(llmClient, never()).complete(anyString());
    }

    @Test
    void artistQuestionUsesTheDefaultCatalog() throws Exception {
        JsonNode body = postQuestion("有多少位艺术家？", null);

        assertThat(body.get("success").asBoolean()).isTrue();
        JsonNode data = body.get("data");
        assertThat(data.get("linkedTables")).extracting(JsonNode::asText).containsExactly("Artist");
        assertThat(data.get("sql").asText()).contains("FROM Artist").doesNotContainIgnoringCase("LIMIT 100")
                .doesNotContain("Greenhouse", "Vessel");
        assertThat(numbers(data.get("rows"))).contains(3L);
    }

    @Test
    void boatQuestionUsesTheFisheryCatalog() throws Exception {
        JsonNode body = postQuestion("有多少艘渔船？", "Fishery");

        assertThat(body.get("success").asBoolean()).isTrue();
        JsonNode data = body.get("data");
        assertThat(data.get("linkedTables")).extracting(JsonNode::asText).containsExactly("Vessel");
        assertThat(data.get("sql").asText()).contains("FROM Vessel").doesNotContainIgnoringCase("LIMIT 100")
                .doesNotContain("Greenhouse", "Artist");
        assertThat(numbers(data.get("rows"))).contains(4L);
    }

    @Test
    void greenhouseQuestionOnFisheryDoesNotCallTheModel() throws Exception {
        clearInvocations(llmClient);
        JsonNode body = postQuestion("有多少座温室？", "fishery");

        assertThat(body.get("success").asBoolean()).isFalse();
        assertThat(body.get("data").get("linkedTables")).isEmpty();
        assertThat(body.get("data").get("rowCount").asInt()).isZero();
        verify(llmClient, never()).complete(anyString());
    }

    @Test
    void artistQuestionOnNurseryDoesNotCallTheModel() throws Exception {
        clearInvocations(llmClient);
        JsonNode body = postQuestion("有多少位艺术家？", "unknown-domain");

        assertThat(body.get("success").asBoolean()).isFalse();
        assertThat(body.get("data").get("linkedTables")).isEmpty();
        assertThat(body.get("data").get("rowCount").asInt()).isZero();
        verify(llmClient, never()).complete(anyString());
    }

    private JsonNode postQuestion(String question, String catalog) throws Exception {
        ObjectNode payload = MAPPER.createObjectNode();
        payload.put("question", question);
        if (catalog != null) {
            payload.put("catalog", catalog);
        }
        MvcResult result = mockMvc.perform(post("/api/nl2sql")
                        .header("Authorization", "Bearer user-tok")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(MAPPER.writeValueAsString(payload)))
                .andExpect(status().isOk())
                .andReturn();
        return MAPPER.readTree(result.getResponse().getContentAsString());
    }

    private static String sqlFromPrompt(String prompt) {
        int rules = prompt.indexOf("Rules:");
        assertThat(rules).isGreaterThan(0);
        String schema = prompt.substring(0, rules);
        assertThat(schema).doesNotContain("Album");
        assertThat(prompt).contains("Use ONLY the following schema");
        if (prompt.contains("每个育苗批次有多少株幼苗？")) {
            assertThat(schema).contains("Seedling.BatchId = Batch.BatchId")
                    .doesNotContain("Vessel");
            return """
                    SELECT Batch.BatchId AS batchId, COUNT(*) AS c
                    FROM Seedling JOIN Batch ON Seedling.BatchId = Batch.BatchId
                    GROUP BY Batch.BatchId ORDER BY Batch.BatchId
                    """;
        }
        if (prompt.contains("有多少位艺术家？")) {
            assertThat(schema).contains("Artist").doesNotContain("Greenhouse").doesNotContain("Vessel");
            return "SELECT COUNT(*) AS c FROM Artist";
        }
        if (prompt.contains("有多少艘渔船？")) {
            assertThat(schema).contains("Vessel").contains("渔船")
                    .doesNotContain("Greenhouse").doesNotContain("Artist");
            return "SELECT COUNT(*) AS c FROM Vessel";
        }
        assertThat(prompt).contains("有多少座温室？");
        assertThat(schema).contains("Greenhouse").doesNotContain("Seedling").doesNotContain("Vessel");
        return "SELECT COUNT(*) AS c FROM Greenhouse";
    }

    private static List<Long> numbers(JsonNode rows) {
        List<Long> values = new ArrayList<>();
        for (JsonNode row : rows) {
            row.fields().forEachRemaining(entry -> {
                if (entry.getValue().isNumber()) {
                    values.add(entry.getValue().longValue());
                }
            });
        }
        return values;
    }

    @TestConfiguration
    static class NurseryCatalog {

        @Bean
        Nl2SqlService nl2SqlService(LlmClient llmClient) throws Exception {
            SchemaDocument document;
            try (InputStream input = UnknownDomainApiTest.class.getResourceAsStream(
                    "/schema/unknown-domain-schema.json")) {
                document = new ObjectMapper().readValue(input, SchemaDocument.class);
            }
            SchemaDocument fisheryDocument;
            try (InputStream input = UnknownDomainApiTest.class.getResourceAsStream(
                    "/schema/fishery-schema.json")) {
                fisheryDocument = new ObjectMapper().readValue(input, SchemaDocument.class);
            }
            SchemaCatalog nursery = new SchemaCatalog(document);
            SchemaCatalog fishery = new SchemaCatalog(fisheryDocument);
            SchemaCatalog chinook = new SchemaCatalog();
            DataSource chinookDb = nurseryDatabase("chinook-api-" + UUID.randomUUID());
            DataSource nurseryDb = nurseryDatabase("nursery-api-" + UUID.randomUUID());
            DataSource fisheryDb = nurseryDatabase("fishery-api-" + UUID.randomUUID());
            try (Connection connection = chinookDb.getConnection();
                 Statement statement = connection.createStatement()) {
                statement.execute("CREATE TABLE Artist (ArtistId INT PRIMARY KEY, Name VARCHAR(100))");
                statement.execute("INSERT INTO Artist (ArtistId, Name) VALUES (1, 'AC/DC'), (2, 'Accept'), (3, 'Aerosmith')");
            }
            try (Connection connection = nurseryDb.getConnection();
                 Statement statement = connection.createStatement()) {
                statement.execute("CREATE TABLE Greenhouse (GreenhouseId INT PRIMARY KEY, Name VARCHAR(100))");
                statement.execute("CREATE TABLE Batch (BatchId INT PRIMARY KEY, GreenhouseId INT)");
                statement.execute("CREATE TABLE Seedling (SeedlingId INT PRIMARY KEY, BatchId INT)");
                statement.execute("INSERT INTO Greenhouse (GreenhouseId, Name) VALUES (1, '东棚'), (2, '西棚')");
                statement.execute("INSERT INTO Batch (BatchId, GreenhouseId) VALUES (1, 1), (2, 1)");
                statement.execute("INSERT INTO Seedling (SeedlingId, BatchId) VALUES (1, 1), (2, 1), (3, 2)");
            }
            try (Connection connection = fisheryDb.getConnection();
                 Statement statement = connection.createStatement()) {
                statement.execute("CREATE TABLE Vessel (VesselId INT PRIMARY KEY, Name VARCHAR(100))");
                statement.execute("INSERT INTO Vessel (VesselId, Name) VALUES (1, '一号'), (2, '二号'), (3, '三号'), (4, '四号')");
            }
            Nl2SqlService service = new Nl2SqlService(
                    llmClient,
                    new SchemaLinker(chinook),
                    chinook,
                    new SqlExecutor(chinookDb, 10, 1000),
                    new QuestionRewriter(),
                    100,
                    1000);
            service.registerCatalog("unknown-domain", nursery, nurseryDb);
            service.registerCatalog("fishery", fishery, fisheryDb);
            return service;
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
}
