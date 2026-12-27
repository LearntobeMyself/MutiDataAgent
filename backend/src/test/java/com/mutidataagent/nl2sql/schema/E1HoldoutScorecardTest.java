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
 * Link-only hold-out for unregistered synonyms. It does not call the LLM or execute SQL.
 */
class E1HoldoutScorecardTest {

    private final ObjectMapper mapper = new ObjectMapper();
    private final SchemaLinker linker = new SchemaLinker(new SchemaCatalog());
    private final QuestionRewriter rewriter = new QuestionRewriter();

    @Test
    void holdoutQuestionsLinkWithoutLexiconCoDesign() throws Exception {
        JsonNode spec = mapper.readTree(questionsPath().toFile());
        ArrayNode rows = mapper.createArrayNode();
        int hits = 0;
        int unchangedOk = 0;
        int unchangedTotal = 0;
        int total = spec.get("questions").size();
        for (JsonNode item : spec.get("questions")) {
            String question = item.get("question").asText();
            QuestionRewrite rewrite = rewriter.rewrite(question);
            SchemaLink after = linker.link(rewrite.rewritten());
            List<String> expectTables = textList(item.get("expectTables"));
            List<String> forbidden = textList(item.get("forbiddenTables"));
            boolean hit = after.tables().containsAll(expectTables)
                    && forbidden.stream().noneMatch(after.tables()::contains);
            if (hit) {
                hits++;
            }
            boolean expectUnchanged = item.path("expectUnchanged").asBoolean(false);
            if (expectUnchanged) {
                unchangedTotal++;
                if (question.equals(rewrite.rewritten()) && rewrite.replacements().isEmpty()) {
                    unchangedOk++;
                }
            }
            ObjectNode row = rows.addObject();
            row.put("id", item.get("id").asText());
            row.put("kind", item.get("kind").asText());
            row.put("before", question);
            row.put("after", rewrite.rewritten());
            row.put("hit", hit);
            row.set("expectTables", mapper.valueToTree(expectTables));
            row.set("forbiddenTables", mapper.valueToTree(forbidden));
            row.set("tables", mapper.valueToTree(after.tables()));
            row.set("replacements", mapper.valueToTree(rewrite.replacements()));
        }
        ObjectNode result = mapper.createObjectNode();
        result.put("split", "holdout");
        result.put("hits", hits);
        result.put("total", total);
        result.put("rate", total == 0 ? 0 : Math.round(hits * 1000.0 / total) / 10.0);
        result.put("unchangedOk", unchangedOk);
        result.put("unchangedTotal", unchangedTotal);
        result.set("questions", rows);
        ResultMeta.stamp(result, spec);
        Files.writeString(resultsPath(), mapper.writerWithDefaultPrettyPrinter().writeValueAsString(result));
        assertThat(total).isGreaterThanOrEqualTo(20);
        assertThat(hits * 1.0 / total).isGreaterThanOrEqualTo(0.9);
        assertThat(unchangedTotal).isGreaterThanOrEqualTo(2);
        assertThat(unchangedOk).isEqualTo(unchangedTotal);
    }

    private static List<String> textList(JsonNode node) {
        List<String> values = new ArrayList<>();
        if (node == null || !node.isArray()) {
            return values;
        }
        for (JsonNode item : node) {
            values.add(item.asText());
        }
        return values;
    }

    private Path questionsPath() {
        Path root = Path.of("tests", "nl2sql", "e1-holdout-questions.json");
        if (Files.exists(root)) {
            return root;
        }
        return Path.of("..", "tests", "nl2sql", "e1-holdout-questions.json");
    }

    private Path resultsPath() {
        return questionsPath().resolveSibling("e1-holdout-results.json");
    }
}
