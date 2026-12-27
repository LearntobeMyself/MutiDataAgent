package com.mutidataagent.nl2sql.schema;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.mutidataagent.nl2sql.Nl2SqlPromptBuilder;
import com.mutidataagent.testing.ResultMeta;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * A new business table is added only as catalog metadata. The SQL prompt template
 * does not name that table.
 */
class NewTableMetadataTest {

    private static final String QUESTION = "有多少个场馆？";

    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    void newTableIsLinkedFromMetadataWithoutPromptEdits() throws Exception {
        SchemaCatalog base = new SchemaCatalog();
        TableDef venue = new TableDef(
                "Venue",
                "演出场馆",
                List.of("场馆"),
                List.of(
                        new ColumnDef("VenueId", "INT", "场馆主键", List.of("场馆编号")),
                        new ColumnDef("Name", "VARCHAR", "场馆名称", List.of("场馆名称"))));
        List<TableDef> tables = new ArrayList<>(base.tables());
        tables.add(venue);
        SchemaCatalog extended = new SchemaCatalog(new SchemaDocument(tables, base.relations()));

        SchemaLink link = new SchemaLinker(extended).link(QUESTION);
        String template = new Nl2SqlPromptBuilder().build("", "");
        String prompt = new Nl2SqlPromptBuilder().build(link.schemaText(), QUESTION);
        String promptSource = Files.readString(promptSource());
        SchemaLink artist = new SchemaLinker(extended).link("有多少位艺术家？");

        assertThat(base.tableNames()).doesNotContain("Venue");
        assertThat(link.tables()).containsExactly("Venue");
        assertThat(link.columns()).contains("Venue.VenueId", "Venue.Name");
        assertThat(link.schemaText()).contains("Venue —").contains("场馆名称").doesNotContain("Artist —");
        assertThat(template).doesNotContain("Venue").doesNotContain("场馆");
        assertThat(promptSource).doesNotContain("Venue").doesNotContain("场馆");
        assertThat(prompt).contains("Venue —").contains("场馆名称").contains(QUESTION);
        assertThat(artist.tables()).containsExactly("Artist");

        ObjectNode report = mapper.createObjectNode();
        report.put("addedTable", "Venue");
        report.put("question", QUESTION);
        report.put("productionCatalogContainsVenue", false);
        report.put("linkedTables", String.join(",", link.tables()));
        report.put("linkedColumns", String.join(",", link.columns()));
        report.put("promptTemplateContainsVenue", false);
        report.put("promptReceivesMetadata", true);
        report.put("artistStillExcludesVenue", true);
        report.put("note", "场馆只加在测试用的目录元数据里，没有改 Prompt，也没有写入 Chinook 目录。");
        ResultMeta.stamp(report, "holdout");
        Files.writeString(resultsPath(), mapper.writerWithDefaultPrettyPrinter().writeValueAsString(report));
    }

    private Path promptSource() {
        Path root = Path.of("backend", "src", "main", "java", "com", "mutidataagent", "nl2sql", "Nl2SqlPromptBuilder.java");
        if (Files.exists(root)) {
            return root;
        }
        return Path.of("..", "backend", "src", "main", "java", "com", "mutidataagent", "nl2sql", "Nl2SqlPromptBuilder.java");
    }

    private Path resultsPath() {
        Path root = Path.of("tests", "nl2sql", "schema-link-metadata-only-results.json");
        if (Files.exists(root.getParent())) {
            return root;
        }
        return Path.of("..", "tests", "nl2sql", "schema-link-metadata-only-results.json");
    }
}
