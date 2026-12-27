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
 * Link-only scorecard for rewritten questions. It does not call the LLM or execute SQL.
 */
class E1RewriteScorecardTest {

    private final ObjectMapper mapper = new ObjectMapper();
    private final SchemaCatalog catalog = new SchemaCatalog();
    private final SchemaLinker linker = new SchemaLinker(catalog);
    private final QuestionRewriter rewriter = new QuestionRewriter();

    @Test
    void canonicalArtistNameIsNotExpanded() {
        QuestionRewrite rewrite = rewriter.rewrite("一共有多少位艺术家？");
        assertThat(rewrite.rewritten()).isEqualTo("一共有多少位艺术家？");
        assertThat(rewrite.replacements()).isEmpty();
    }

    @Test
    void rewrittenQuestionsLinkToTheExpectedTable() throws Exception {
        JsonNode spec = mapper.readTree(questionsPath().toFile());
        ArrayNode rows = mapper.createArrayNode();
        int hits = 0;
        int total = spec.get("questions").size();
        for (JsonNode item : spec.get("questions")) {
            String question = item.get("question").asText();
            String expectTable = item.get("expectTable").asText();
            QuestionRewrite rewrite = rewriter.rewrite(question);
            SchemaLink before = linker.link(question);
            SchemaLink after = linker.link(rewrite.rewritten());
            boolean hit = after.tables().contains(expectTable);
            if (hit) {
                hits++;
            }
            ObjectNode row = rows.addObject();
            row.put("id", item.get("id").asText());
            row.put("kind", item.get("kind").asText());
            row.put("before", question);
            row.put("after", rewrite.rewritten());
            row.put("hit", hit);
            row.put("expectTable", expectTable);
            row.set("tablesBefore", mapper.valueToTree(before.tables()));
            row.set("tables", mapper.valueToTree(after.tables()));
            row.set("columns", mapper.valueToTree(columnsOf(after, expectTable)));
            row.set("replacements", mapper.valueToTree(rewrite.replacements()));
        }
        ObjectNode result = mapper.createObjectNode();
        result.put("hits", hits);
        result.put("total", total);
        result.put("rate", total == 0 ? 0 : Math.round(hits * 1000.0 / total) / 10.0);
        result.set("questions", rows);
        ResultMeta.stamp(result, spec);
        Files.writeString(resultsPath(), mapper.writerWithDefaultPrettyPrinter().writeValueAsString(result));
        assertThat(total).isGreaterThanOrEqualTo(15);
        assertThat(hits).isEqualTo(total);
    }

    private List<String> columnsOf(SchemaLink link, String table) {
        List<String> columns = new ArrayList<>();
        for (String column : link.columns()) {
            if (column.startsWith(table + ".")) {
                columns.add(column);
            }
        }
        return columns;
    }

    private Path questionsPath() {
        Path root = Path.of("tests", "nl2sql", "e1-questions.json");
        if (Files.exists(root)) {
            return root;
        }
        return Path.of("..", "tests", "nl2sql", "e1-questions.json");
    }

    private Path resultsPath() {
        return questionsPath().resolveSibling("e1-results.json");
    }
}
