package com.mutidataagent.nl2sql.schema;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.mutidataagent.nl2sql.LlmClient;
import com.mutidataagent.nl2sql.Nl2SqlRequest;
import com.mutidataagent.nl2sql.Nl2SqlResponse;
import com.mutidataagent.nl2sql.Nl2SqlService;
import com.mutidataagent.nl2sql.QuestionRewriter;
import com.mutidataagent.nl2sql.SqlExecutor;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import javax.sql.DataSource;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The real client from the local .env. The key stays in that file and is not
 * written into the test. Nursery and fishery are still only metadata plus H2.
 * Default test runs skip this group so a machine without the key does not call DeepSeek.
 */
@Tag("integration")
class RegisteredCatalogLiveModelTest {

    private static Nl2SqlService service;

    @BeforeAll
    static void setUp() throws Exception {
        Path env = Path.of(".env");
        if (!Files.exists(env)) {
            env = Path.of("..", ".env");
        }
        assertThat(Files.exists(env)).as(".env").isTrue();
        String baseUrl = "";
        String apiKey = "";
        String model = "";
        for (String line : Files.readAllLines(env)) {
            String trimmed = line.trim();
            if (trimmed.isEmpty() || trimmed.startsWith("#") || !trimmed.contains("=")) {
                continue;
            }
            int split = trimmed.indexOf('=');
            String name = trimmed.substring(0, split).trim();
            String value = trimmed.substring(split + 1).trim();
            if ("LLM_BASE_URL".equals(name)) {
                baseUrl = value;
            } else if ("LLM_API_KEY".equals(name)) {
                apiKey = value;
            } else if ("LLM_MODEL".equals(name)) {
                model = value;
            }
        }
        assertThat(baseUrl).isNotBlank();
        assertThat(apiKey).isNotBlank();
        assertThat(model).isNotBlank();
        LlmClient client = new LlmClient(baseUrl, apiKey, model);
        assertThat(client.isConfigured()).isTrue();

        SchemaCatalog chinook = new SchemaCatalog();
        SchemaCatalog nursery = loadTestSchema("/schema/unknown-domain-schema.json");
        SchemaCatalog fishery = loadTestSchema("/schema/fishery-schema.json");
        DataSource chinookDb = database("live-chinook-" + UUID.randomUUID());
        DataSource nurseryDb = database("live-nursery-" + UUID.randomUUID());
        DataSource fisheryDb = database("live-fishery-" + UUID.randomUUID());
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
                client,
                new SchemaLinker(chinook),
                chinook,
                new SqlExecutor(chinookDb, 10, 1000),
                new QuestionRewriter(),
                100,
                1000);
        service.registerCatalog("nursery", nursery, nurseryDb);
        service.registerCatalog("fishery", fishery, fisheryDb);
    }

    @Test
    void deepseekCountsArtistsGreenhousesAndVessels() {
        Nl2SqlResponse artists = service.ask(new Nl2SqlRequest("有多少位艺术家？", null, null, null));
        Nl2SqlResponse greenhouses = service.ask(new Nl2SqlRequest("有多少座温室？", null, null, "nursery"));
        Nl2SqlResponse vessels = service.ask(new Nl2SqlRequest("有多少艘渔船？", null, null, "fishery"));

        assertThat(artists.error()).isNull();
        assertThat(artists.linkedTables()).containsExactly("Artist");
        assertThat(artists.sql()).contains("Artist");
        assertThat(numbers(artists)).contains(3L);

        assertThat(greenhouses.error()).isNull();
        assertThat(greenhouses.linkedTables()).containsExactly("Greenhouse");
        assertThat(greenhouses.sql()).contains("Greenhouse").doesNotContain("Artist", "Vessel");
        assertThat(numbers(greenhouses)).contains(2L);

        assertThat(vessels.error()).isNull();
        assertThat(vessels.linkedTables()).containsExactly("Vessel");
        assertThat(vessels.sql()).contains("Vessel").doesNotContain("Artist", "Greenhouse");
        assertThat(numbers(vessels)).contains(4L);
    }

    private static SchemaCatalog loadTestSchema(String resource) throws Exception {
        try (var input = RegisteredCatalogLiveModelTest.class.getResourceAsStream(resource)) {
            assertThat(input).as(resource).isNotNull();
            return new SchemaCatalog(new ObjectMapper().readValue(input, SchemaDocument.class));
        }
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
