package com.mutidataagent.nl2sql.schema;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.mutidataagent.testing.ResultMeta;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Link-only scorecard. It does not call the LLM or execute SQL.
 */
class B1LinkScorecardTest {

    private final ObjectMapper mapper = new ObjectMapper();
    private final SchemaCatalog chinook = new SchemaCatalog();
    private final SchemaCatalog adventureWorks = SchemaCatalog.fromClasspath("/schema/adventureworks-schema.json");

    @Test
    void catalogsHaveTheRequiredScale() {
        assertThat(chinook.tables()).hasSize(11);
        assertThat(adventureWorks.tables().size()).isGreaterThanOrEqualTo(30);
    }

    @Test
    void linkingScorecardMeetsNinetyPercent() throws Exception {
        JsonNode spec = mapper.readTree(questionsPath().toFile());
        ArrayNode chinookRows = mapper.createArrayNode();
        int chinookHits = score(spec.get("chinook"), chinook, false, chinookRows);
        ArrayNode adventureRows = mapper.createArrayNode();
        int adventureHits = score(spec.get("adventureWorks"), adventureWorks, true, adventureRows);

        int chinookTotal = spec.get("chinook").size();
        int adventureTotal = spec.get("adventureWorks").size();
        ObjectNode report = mapper.createObjectNode();
        report.put("chinookTables", chinook.tables().size());
        report.put("chinookQuestions", chinookTotal);
        report.put("chinookHits", chinookHits);
        report.put("chinookTableHitRate", rate(chinookHits, chinookTotal));
        report.put("adventureWorksTables", adventureWorks.tables().size());
        report.put("adventureWorksQuestions", adventureTotal);
        report.put("adventureWorksTopHits", adventureHits);
        report.put("adventureWorksTopHitRate", rate(adventureHits, adventureTotal));
        report.put("note", "只链接，不执行 SQL。AdventureWorks 只使用表和字段元数据。");
        report.set("chinook", chinookRows);
        report.set("adventureWorks", adventureRows);
        ResultMeta.stamp(report, spec);
        Files.writeString(resultsPath(), mapper.writerWithDefaultPrettyPrinter().writeValueAsString(report));

        assertThat(chinookHits).isEqualTo(chinookTotal);
        assertThat(adventureHits).isEqualTo(adventureTotal);
    }

    private int score(JsonNode cases, SchemaCatalog catalog, boolean topTableMode, ArrayNode rows) {
        SchemaLinker linker = new SchemaLinker(catalog);
        int hits = 0;
        for (JsonNode item : cases) {
            String question = item.get("question").asText();
            SchemaLink link = linker.link(question);
            List<String> missingTables = missing(textList(item.get("expectedTables")), link.tables());
            List<String> wrongTables = overlap(textList(item.get("forbiddenTables")), link.tables());
            List<String> missingColumns = missing(textList(item.get("requiredColumns")), link.columns());
            String topTable = topTable(question, link, catalog);
            boolean topOk = !topTableMode || item.get("expectedTop").asText().equals(topTable);
            boolean leakedSchema = false;
            for (String forbidden : textList(item.get("forbiddenTables"))) {
                if (link.schemaText().contains(forbidden + " —")) {
                    leakedSchema = true;
                    if (!wrongTables.contains(forbidden)) {
                        wrongTables.add(forbidden);
                    }
                }
            }
            boolean success = missingTables.isEmpty() && wrongTables.isEmpty() && missingColumns.isEmpty() && topOk && !leakedSchema;
            if (success) {
                hits++;
            }
            ObjectNode row = mapper.createObjectNode();
            row.put("id", item.get("id").asText());
            row.put("question", question);
            row.put("success", success);
            row.put("topTable", topTable);
            row.put("linkedTables", String.join(",", link.tables()));
            row.put("missingTables", String.join(",", missingTables));
            row.put("wrongTables", String.join(",", wrongTables));
            row.put("missingColumns", String.join(",", missingColumns));
            rows.add(row);
        }
        return hits;
    }

    private String topTable(String question, SchemaLink link, SchemaCatalog catalog) {
        String normalized = question.toLowerCase(Locale.ROOT);
        String bestTable = null;
        int bestLength = -1;
        for (TableDef table : catalog.tables()) {
            if (!link.tables().contains(table.name())) {
                continue;
            }
            int length = longestAlias(normalized, table);
            if (length > bestLength) {
                bestLength = length;
                bestTable = table.name();
            }
        }
        return bestTable;
    }

    private int longestAlias(String question, TableDef table) {
        int best = containedLength(question, table.aliases());
        for (ColumnDef column : table.columns()) {
            best = Math.max(best, containedLength(question, column.aliases()));
        }
        return best;
    }

    private int containedLength(String question, List<String> aliases) {
        int best = -1;
        if (aliases == null) {
            return best;
        }
        for (String alias : aliases) {
            if (alias != null && alias.length() >= 2 && question.contains(alias.toLowerCase(Locale.ROOT))) {
                best = Math.max(best, alias.length());
            }
        }
        return best;
    }

    private List<String> textList(JsonNode node) {
        List<String> values = new ArrayList<>();
        if (node == null || !node.isArray()) {
            return values;
        }
        node.forEach(item -> values.add(item.asText()));
        return values;
    }

    private List<String> missing(List<String> expected, List<String> actual) {
        List<String> missing = new ArrayList<>();
        for (String item : expected) {
            if (!actual.contains(item)) {
                missing.add(item);
            }
        }
        return missing;
    }

    private List<String> overlap(List<String> left, List<String> right) {
        List<String> found = new ArrayList<>();
        for (String item : left) {
            if (right.contains(item)) {
                found.add(item);
            }
        }
        return found;
    }

    private double rate(int hits, int total) {
        return total == 0 ? 0 : Math.round(hits * 1000.0 / total) / 10.0;
    }

    private Path questionsPath() {
        Path root = Path.of("tests", "nl2sql", "b1-questions.json");
        if (Files.exists(root)) {
            return root;
        }
        return Path.of("..", "tests", "nl2sql", "b1-questions.json");
    }

    private Path resultsPath() {
        return questionsPath().resolveSibling("b1-results.json");
    }
}
