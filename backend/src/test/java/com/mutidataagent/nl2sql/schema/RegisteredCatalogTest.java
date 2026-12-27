package com.mutidataagent.nl2sql.schema;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.mutidataagent.nl2sql.LlmClient;
import com.mutidataagent.nl2sql.Nl2SqlPromptBuilder;
import com.mutidataagent.nl2sql.Nl2SqlRequest;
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
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Chinook stays the default. Nursery and fishery are registered only as metadata
 * plus their own databases. A question may read the catalog it names, and no other.
 */
@ExtendWith(MockitoExtension.class)
class RegisteredCatalogTest {

    @Mock
    private LlmClient llmClient;

    private SchemaCatalog fishery;
    private DataSource chinookDb;
    private DataSource nurseryDb;
    private DataSource fisheryDb;
    private Nl2SqlService service;

    @BeforeEach
    void setUp() throws Exception {
        SchemaCatalog chinook = new SchemaCatalog();
        SchemaCatalog nursery = load("/schema/unknown-domain-schema.json");
        fishery = load("/schema/fishery-schema.json");
        chinookDb = database("chinook-" + UUID.randomUUID());
        nurseryDb = database("nursery-" + UUID.randomUUID());
        fisheryDb = database("fishery-" + UUID.randomUUID());
        execute(chinookDb, """
                CREATE TABLE Artist (ArtistId INT PRIMARY KEY, Name VARCHAR(100));
                INSERT INTO Artist (ArtistId, Name) VALUES (1, 'AC/DC'), (2, 'Accept'), (3, 'Aerosmith')
                """);
        execute(nurseryDb, """
                CREATE TABLE Greenhouse (GreenhouseId INT PRIMARY KEY, Name VARCHAR(100));
                CREATE TABLE Batch (BatchId INT PRIMARY KEY, GreenhouseId INT);
                CREATE TABLE Seedling (SeedlingId INT PRIMARY KEY, BatchId INT);
                INSERT INTO Greenhouse (GreenhouseId, Name) VALUES (1, '东棚'), (2, '西棚');
                INSERT INTO Batch (BatchId, GreenhouseId) VALUES (1, 1), (2, 1);
                INSERT INTO Seedling (SeedlingId, BatchId) VALUES (1, 1), (2, 1), (3, 2)
                """);
        execute(fisheryDb, """
                CREATE TABLE Vessel (VesselId INT PRIMARY KEY, Name VARCHAR(100));
                INSERT INTO Vessel (VesselId, Name) VALUES (1, '一号'), (2, '二号'), (3, '三号'), (4, '四号')
                """);
        service = new Nl2SqlService(
                llmClient,
                new SchemaLinker(chinook),
                chinook,
                new SqlExecutor(chinookDb, 10, 1000),
                new QuestionRewriter(),
                100,
                1000);
        service.registerCatalog("nursery", nursery, nurseryDb);
        service.registerCatalog("fishery", fishery, fisheryDb);
        lenient().when(llmClient.isConfigured()).thenReturn(true);
        lenient().doAnswer(invocation -> sqlFromPrompt(invocation.getArgument(0)))
                .when(llmClient).complete(anyString());
    }

    @Test
    void defaultCatalogCountsChinookArtists() {
        Nl2SqlResponse response = service.ask(new Nl2SqlRequest("有多少位艺术家？", null, null, null));

        assertThat(response.error()).isNull();
        assertThat(response.linkedTables()).containsExactly("Artist");
        assertThat(response.sql()).contains("FROM Artist").doesNotContainIgnoringCase("LIMIT 100").doesNotContain("Vessel", "Greenhouse");
        assertThat(numbers(response)).contains(3L);
    }

    @Test
    void nurseryCatalogCountsGreenhouses() {
        Nl2SqlResponse response = service.ask(new Nl2SqlRequest("有多少座温室？", null, null, "nursery"));

        assertThat(response.error()).isNull();
        assertThat(response.linkedTables()).containsExactly("Greenhouse");
        assertThat(response.sql()).contains("FROM Greenhouse").doesNotContainIgnoringCase("LIMIT 100").doesNotContain("Artist", "Vessel");
        assertThat(numbers(response)).contains(2L);
    }

    @Test
    void fisheryCatalogCountsVessels() {
        Nl2SqlResponse response = service.ask(new Nl2SqlRequest("有多少艘渔船？", null, null, " Fishery "));

        assertThat(response.error()).isNull();
        assertThat(response.linkedTables()).containsExactly("Vessel");
        assertThat(response.sql()).contains("FROM Vessel").doesNotContainIgnoringCase("LIMIT 100").doesNotContain("Artist", "Greenhouse");
        assertThat(numbers(response)).contains(4L);
    }

    @Test
    void nurseryQuestionDoesNotRunOnTheFisheryCatalog() {
        clearInvocations(llmClient);
        Nl2SqlResponse response = service.ask(new Nl2SqlRequest("有多少座温室？", null, null, "fishery"));

        assertThat(response.error()).isNotBlank();
        assertThat(response.linkedTables()).isEmpty();
        assertThat(response.rowCount()).isZero();
        verify(llmClient, never()).complete(anyString());
    }

    @Test
    void fisheryQuestionDoesNotRunOnTheNurseryCatalog() {
        clearInvocations(llmClient);
        Nl2SqlResponse response = service.ask(new Nl2SqlRequest("有多少艘渔船？", null, null, "nursery"));

        assertThat(response.error()).isNotBlank();
        assertThat(response.linkedTables()).isEmpty();
        assertThat(response.rowCount()).isZero();
        verify(llmClient, never()).complete(anyString());
    }

    @Test
    void chinookQuestionDoesNotRunOnTheNurseryCatalog() {
        clearInvocations(llmClient);
        Nl2SqlResponse response = service.ask(new Nl2SqlRequest("有多少位艺术家？", null, null, "nursery"));

        assertThat(response.error()).isNotBlank();
        assertThat(response.linkedTables()).doesNotContain("Artist");
        assertThat(response.rowCount()).isZero();
        verify(llmClient, never()).complete(anyString());
    }

    @Test
    void promptsContainOnlyTheSelectedSchema() {
        assertThat(new Nl2SqlPromptBuilder().build("", ""))
                .doesNotContain("Vessel", "渔船", "Greenhouse", "温室");

        service.ask(new Nl2SqlRequest("有多少位艺术家？", null, null, null));
        service.ask(new Nl2SqlRequest("有多少座温室？", null, null, "nursery"));
        service.ask(new Nl2SqlRequest("有多少艘渔船？", null, null, "fishery"));
    }

    @Test
    void sqlNamingAnotherCatalogIsRejected() {
        doAnswer(invocation -> {
            String schema = schemaOf(invocation.getArgument(0));
            assertThat(schema).contains("Greenhouse").doesNotContain("Artist").doesNotContain("Vessel");
            return "SELECT COUNT(*) AS c FROM Artist";
        }).when(llmClient).complete(anyString());

        Nl2SqlResponse rejected = service.ask(new Nl2SqlRequest("有多少座温室？", null, null, "nursery"));

        assertThat(rejected.error()).isNotBlank();
        assertThat(rejected.rowCount()).isZero();
        assertThat(numbers(rejected)).doesNotContain(3L);

        doAnswer(invocation -> sqlFromPrompt(invocation.getArgument(0)))
                .when(llmClient).complete(anyString());
        Nl2SqlResponse again = service.ask(new Nl2SqlRequest("有多少座温室？", null, null, "nursery"));
        assertThat(again.error()).isNull();
        assertThat(numbers(again)).contains(2L);
    }

    @Test
    void unsafeCatalogNamesAreRejected() {
        assertThatThrownBy(() -> service.registerCatalog("adventureworks", fishery, fisheryDb))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.registerCatalog("../fishery", fishery, fisheryDb))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.registerCatalog("fishery schema", fishery, fisheryDb))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.registerCatalog(null, fishery, fisheryDb))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.registerCatalog("fishery", null, fisheryDb))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.registerCatalog("fishery", fishery, null))
                .isInstanceOf(IllegalArgumentException.class);

        clearInvocations(llmClient);
        Nl2SqlResponse response = service.ask(new Nl2SqlRequest("有多少艘渔船？", null, null, "adventureworks"));
        assertThat(response.error()).contains("AdventureWorks");
        assertThat(response.rowCount()).isZero();
        verify(llmClient, never()).complete(anyString());
    }

    @Test
    void reregisteringACatalogUsesTheNewDatabase() throws Exception {
        DataSource oneBoat = database("fishery-one-" + UUID.randomUUID());
        execute(oneBoat, """
                CREATE TABLE Vessel (VesselId INT PRIMARY KEY, Name VARCHAR(100));
                INSERT INTO Vessel (VesselId, Name) VALUES (1, '只剩一艘')
                """);
        service.registerCatalog("fishery", fishery, oneBoat);

        Nl2SqlResponse response = service.ask(new Nl2SqlRequest("有多少艘渔船？", null, null, "fishery"));

        assertThat(response.error()).isNull();
        assertThat(numbers(response)).contains(1L);
        Nl2SqlResponse nursery = service.ask(new Nl2SqlRequest("有多少座温室？", null, null, "nursery"));
        assertThat(numbers(nursery)).contains(2L);
    }

    private static String sqlFromPrompt(String prompt) {
        String schema = schemaOf(prompt);
        assertThat(schema).doesNotContain("Album");
        if (prompt.contains("有多少位艺术家？")) {
            assertThat(schema).contains("Artist").doesNotContain("Greenhouse").doesNotContain("Vessel");
            return "SELECT COUNT(*) AS c FROM Artist";
        }
        if (prompt.contains("有多少座温室？")) {
            assertThat(schema).contains("Greenhouse").doesNotContain("Artist").doesNotContain("Vessel");
            return "SELECT COUNT(*) AS c FROM Greenhouse";
        }
        assertThat(prompt).contains("有多少艘渔船？");
        assertThat(schema).contains("Vessel").contains("渔船").doesNotContain("Greenhouse").doesNotContain("Artist");
        return "SELECT COUNT(*) AS c FROM Vessel";
    }

    private static String schemaOf(String prompt) {
        int rules = prompt.indexOf("Rules:");
        assertThat(rules).isGreaterThan(0);
        return prompt.substring(0, rules);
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

    private static SchemaCatalog load(String resource) throws Exception {
        try (InputStream input = RegisteredCatalogTest.class.getResourceAsStream(resource)) {
            assertThat(input).as(resource).isNotNull();
            return new SchemaCatalog(new ObjectMapper().readValue(input, SchemaDocument.class));
        }
    }

    private static void execute(DataSource dataSource, String sql) throws Exception {
        try (Connection connection = dataSource.getConnection();
             Statement statement = connection.createStatement()) {
            for (String command : sql.split(";")) {
                if (!command.isBlank()) {
                    statement.execute(command.trim());
                }
            }
        }
    }

    private static DataSource database(String name) {
        DriverManagerDataSource dataSource = new DriverManagerDataSource();
        dataSource.setDriverClassName("org.h2.Driver");
        dataSource.setUrl("jdbc:h2:mem:" + name + ";DB_CLOSE_DELAY=-1;MODE=MySQL");
        dataSource.setUsername("sa");
        dataSource.setPassword("");
        return dataSource;
    }
}
