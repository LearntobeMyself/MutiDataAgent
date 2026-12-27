package com.mutidataagent.nl2sql.schema;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.mutidataagent.nl2sql.Nl2SqlPromptBuilder;
import com.mutidataagent.nl2sql.SqlExecutor;
import com.mutidataagent.nl2sql.SqlGuard;
import com.mutidataagent.nl2sql.SqlGuardResult;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import javax.sql.DataSource;
import java.io.InputStream;
import java.sql.Connection;
import java.sql.Statement;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * A domain that does not appear in the SQL prompt. Linking must come only from
 * the schema metadata file.
 */
class UnknownDomainSchemaTest {

    private static SchemaCatalog catalog;

    @BeforeAll
    static void loadCatalog() throws Exception {
        try (InputStream input = UnknownDomainSchemaTest.class.getResourceAsStream(
                "/schema/unknown-domain-schema.json")) {
            assertThat(input).as("unknown-domain schema metadata").isNotNull();
            SchemaDocument document = new ObjectMapper().readValue(input, SchemaDocument.class);
            catalog = new SchemaCatalog(document);
        }
    }

    @Test
    void greenhouseQuestionLinksOnlyTheNewTable() {
        SchemaLink link = new SchemaLinker(catalog).link("有多少座温室？");
        assertThat(link.tables()).containsExactly("Greenhouse");
        assertThat(link.schemaText()).contains("GreenhouseId").contains("温室名称");
        assertThat(link.schemaText()).doesNotContain("Seedling", "Batch");
    }

    @Test
    void seedlingQuestionLinksTheMetadataJoin() {
        SchemaLink link = new SchemaLinker(catalog).link("每个育苗批次有多少株幼苗？");
        assertThat(link.tables()).containsExactlyInAnyOrder("Batch", "Seedling");
        assertThat(link.schemaText()).contains("Seedling.BatchId = Batch.BatchId");
        assertThat(link.tables()).doesNotContain("Greenhouse");
    }

    @Test
    void unregisteredWordLinksNothing() {
        SchemaLink link = new SchemaLinker(catalog).link("有多少艘渔船？");
        assertThat(link.tables()).isEmpty();
        assertThat(link.schemaText()).isBlank();
    }

    @Test
    void sqlPromptGainsTheSchemaTextWithoutNewDomainExamples() {
        SchemaLink link = new SchemaLinker(catalog).link("有多少座温室？");
        Nl2SqlPromptBuilder builder = new Nl2SqlPromptBuilder();
        String template = builder.build("", "");
        String prompted = builder.build(link.schemaText(), "");

        assertThat(template).doesNotContain("Greenhouse", "温室", "Seedling", "幼苗", "育苗批次");
        assertThat(prompted).contains(link.schemaText());
        assertThat(prompted.length()).isGreaterThan(template.length());
        assertThat(prompted.length() - template.length()).isEqualTo(link.schemaText().length());
    }

    @Test
    void promptGrowthIsOnlyTheLinkedSchema() {
        Nl2SqlPromptBuilder builder = new Nl2SqlPromptBuilder();
        String template = builder.build("", "");
        SchemaLink chinook = new SchemaLinker(new SchemaCatalog()).link("有多少位艺术家？");
        SchemaLink nursery = new SchemaLinker(catalog).link("有多少座温室？");
        String chinookPrompt = builder.build(chinook.schemaText(), "");
        String nurseryPrompt = builder.build(nursery.schemaText(), "");

        assertThat(chinook.tables()).containsExactly("Artist");
        assertThat(nursery.tables()).containsExactly("Greenhouse");
        assertThat(chinook.schemaText()).doesNotContain("Greenhouse", "温室");
        assertThat(nursery.schemaText()).doesNotContain("Artist", "Album");
        assertThat(chinookPrompt.length() - template.length()).isEqualTo(chinook.schemaText().length());
        assertThat(nurseryPrompt.length() - template.length()).isEqualTo(nursery.schemaText().length());
        assertThat(template).hasSize(1948);
        assertThat(chinook.schemaText()).hasSize(79);
        assertThat(chinookPrompt).hasSize(2027);
        assertThat(nursery.schemaText()).hasSize(73);
        assertThat(nurseryPrompt).hasSize(2021);
    }

    @Test
    void linkedGreenhouseCountRunsOnAThrowawayDatabase() throws Exception {
        SchemaLink link = new SchemaLinker(catalog).link("有多少座温室？");
        assertThat(link.tables()).containsExactly("Greenhouse");
        String sql = "SELECT COUNT(*) AS c FROM " + link.tables().getFirst();
        SqlGuardResult guard = new SqlGuard(1000).inspect(sql, Set.copyOf(link.tables()));
        assertThat(guard.accepted()).isTrue();

        DataSource dataSource = nurseryDatabase();
        try (Connection connection = dataSource.getConnection();
             Statement statement = connection.createStatement()) {
            statement.execute("CREATE TABLE Greenhouse (GreenhouseId INT PRIMARY KEY, Name VARCHAR(100))");
            statement.execute("INSERT INTO Greenhouse (GreenhouseId, Name) VALUES (1, '东棚'), (2, '西棚')");
        }
        SqlExecutor.QueryResult result = new SqlExecutor(dataSource, 10, 1000).execute(dataSource, guard.sql());
        assertThat(result.rowCount()).isEqualTo(1);
        Object count = result.rows().getFirst().values().iterator().next();
        assertThat(((Number) count).longValue()).isEqualTo(2L);

        SchemaLink unknown = new SchemaLinker(catalog).link("有多少艘渔船？");
        assertThat(unknown.tables()).isEmpty();
    }

    @Test
    void linkedSeedlingCountRunsOnAThrowawayDatabase() throws Exception {
        SchemaLink link = new SchemaLinker(catalog).link("每个育苗批次有多少株幼苗？");
        assertThat(link.tables()).containsExactlyInAnyOrder("Batch", "Seedling");
        String relation = link.schemaText().lines()
                .filter(line -> line.contains(" = "))
                .findFirst()
                .orElseThrow();
        assertThat(relation).isEqualTo("Seedling.BatchId = Batch.BatchId");
        String sql = "SELECT Batch.BatchId AS batchId, COUNT(*) AS c FROM Seedling JOIN Batch ON "
                + relation + " GROUP BY Batch.BatchId ORDER BY Batch.BatchId";
        assertThat(sql).doesNotContain("Greenhouse");
        SqlGuardResult guard = new SqlGuard(1000).inspect(sql, Set.copyOf(link.tables()));
        assertThat(guard.accepted()).isTrue();

        DataSource dataSource = nurseryDatabase("nursery-batch");
        try (Connection connection = dataSource.getConnection();
             Statement statement = connection.createStatement()) {
            statement.execute("CREATE TABLE Batch (BatchId INT PRIMARY KEY, GreenhouseId INT)");
            statement.execute("CREATE TABLE Seedling (SeedlingId INT PRIMARY KEY, BatchId INT)");
            statement.execute("INSERT INTO Batch (BatchId, GreenhouseId) VALUES (1, 1), (2, 1)");
            statement.execute("INSERT INTO Seedling (SeedlingId, BatchId) VALUES (1, 1), (2, 1), (3, 2)");
        }
        SqlExecutor.QueryResult result = new SqlExecutor(dataSource, 10, 1000).execute(dataSource, guard.sql());
        assertThat(result.rowCount()).isEqualTo(2);
        assertThat(result.rows()).extracting(row -> ((Number) row.values().stream().toList().get(1)).longValue())
                .containsExactly(2L, 1L);
    }

    private static DataSource nurseryDatabase() {
        return nurseryDatabase("nursery-domain");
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
