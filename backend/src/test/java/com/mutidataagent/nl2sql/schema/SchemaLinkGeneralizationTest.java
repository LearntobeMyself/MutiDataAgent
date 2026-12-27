package com.mutidataagent.nl2sql.schema;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.mutidataagent.nl2sql.QuestionRewrite;
import com.mutidataagent.nl2sql.QuestionRewriter;
import com.mutidataagent.testing.ResultMeta;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Link-only generalization scorecard. It does not call the LLM or execute SQL.
 */
class SchemaLinkGeneralizationTest {

    private final ObjectMapper mapper = new ObjectMapper();
    private final SchemaLinker linker = new SchemaLinker(new SchemaCatalog());
    private final QuestionRewriter rewriter = new QuestionRewriter();

    @Test
    void unseenPhrasingsStayOutOfTheBusinessLexicon() throws Exception {
        JsonNode words = mapper.readTree(QuestionRewriter.class.getResourceAsStream("/schema/business-words.json"));
        JsonNode spec = mapper.readTree(questionsPath().toFile());
        for (JsonNode item : spec.get("questions")) {
            String question = item.get("question").asText();
            for (JsonNode rule : words.get("rules")) {
                String from = rule.get("from").asText();
                assertThat(question).as(item.get("id").asText()).doesNotContain(from);
            }
        }
    }

    @Test
    void linkingScorecardRecordsTableColumnAndWrongPath() throws Exception {
        JsonNode spec = mapper.readTree(questionsPath().toFile());
        ArrayNode rows = mapper.createArrayNode();
        int tableHits = 0;
        int columnHits = 0;
        int wrongPaths = 0;
        int unseen = 0;
        int confusable = 0;
        int nameId = 0;
        for (JsonNode item : spec.get("questions")) {
            String kind = item.get("kind").asText();
            if ("unseen".equals(kind)) {
                unseen++;
            } else if ("confusable".equals(kind)) {
                confusable++;
            } else if ("nameId".equals(kind)) {
                nameId++;
            }
            String question = item.get("question").asText();
            QuestionRewrite rewrite = rewriter.rewrite(question);
            SchemaLink link = linker.link(rewrite.rewritten());
            List<String> expected = textList(item.get("expectedTables"));
            List<String> missingTables = missing(expected, link.tables());
            List<String> forbiddenHits = overlap(textList(item.get("forbiddenTables")), link.tables());
            List<String> missingColumns = missing(textList(item.get("requiredColumns")), link.columns());
            List<String> extraTables = unexpected(link.tables(), expected);
            boolean tableOk = missingTables.isEmpty() && forbiddenHits.isEmpty();
            boolean columnOk = missingColumns.isEmpty();
            boolean pathOk = extraTables.isEmpty() && forbiddenHits.isEmpty();
            if (tableOk) {
                tableHits++;
            }
            if (columnOk) {
                columnHits++;
            }
            if (!pathOk) {
                wrongPaths++;
            }
            ObjectNode row = mapper.createObjectNode();
            row.put("id", item.get("id").asText());
            row.put("kind", kind);
            row.put("question", question);
            row.put("rewritten", rewrite.rewritten());
            row.put("rewriteChanged", !question.equals(rewrite.rewritten()));
            row.put("tableOk", tableOk);
            row.put("columnOk", columnOk);
            row.put("pathOk", pathOk);
            row.put("linkedTables", String.join(",", link.tables()));
            row.put("missingTables", String.join(",", missingTables));
            row.put("forbiddenHits", String.join(",", forbiddenHits));
            row.put("missingColumns", String.join(",", missingColumns));
            row.put("extraTables", String.join(",", extraTables));
            row.put("reasons", String.join(" | ", link.reasons()));
            rows.add(row);
        }

        int total = spec.get("questions").size();
        ObjectNode report = mapper.createObjectNode();
        report.put("questions", total);
        report.put("unseen", unseen);
        report.put("confusable", confusable);
        report.put("nameId", nameId);
        report.put("tableHits", tableHits);
        report.put("columnHits", columnHits);
        report.put("wrongPaths", wrongPaths);
        report.put("tableHitRate", rate(tableHits, total));
        report.put("columnHitRate", rate(columnHits, total));
        report.put("wrongPathRate", rate(wrongPaths, total));
        report.put("note", "只链接，不调用模型，不执行 SQL。问法不包含业务词表的 from。");
        report.set("rows", rows);
        ResultMeta.stamp(report, spec);
        Files.writeString(resultsPath(), mapper.writerWithDefaultPrettyPrinter().writeValueAsString(report));

        assertThat(unseen).isGreaterThanOrEqualTo(5);
        assertThat(confusable).isGreaterThanOrEqualTo(3);
        assertThat(nameId).isGreaterThanOrEqualTo(3);
        assertThat(tableHits).isEqualTo(total);
        assertThat(columnHits).isEqualTo(total);
        assertThat(wrongPaths).isZero();
        assertThat(rows).allSatisfy(row -> assertThat(row.get("rewriteChanged").asBoolean()).isFalse());
    }

    private List<String> unexpected(List<String> linked, List<String> expected) {
        List<String> extra = new ArrayList<>();
        for (String table : linked) {
            if (!expected.contains(table)) {
                extra.add(table);
            }
        }
        return extra;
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
        Path root = Path.of("tests", "nl2sql", "schema-link-generalization-questions.json");
        if (Files.exists(root)) {
            return root;
        }
        return Path.of("..", "tests", "nl2sql", "schema-link-generalization-questions.json");
    }

    private Path resultsPath() {
        return questionsPath().resolveSibling("schema-link-generalization-results.json");
    }
}
