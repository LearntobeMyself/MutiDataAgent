package com.mutidataagent.nl2sql;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.mutidataagent.nl2sql.schema.SchemaCatalog;
import com.mutidataagent.nl2sql.schema.SchemaLink;
import com.mutidataagent.nl2sql.schema.SchemaLinker;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class RewriteGeneralizationLinkTest {

    private final ObjectMapper mapper = new ObjectMapper();
    private final QuestionRewriter rewriter = new QuestionRewriter();
    private final SchemaLinker linker = new SchemaLinker(new SchemaCatalog());

    @Test
    void everyRobustQuestionLinksAfterRewrite() throws Exception {
        JsonNode spec = mapper.readTree(questionsPath().toFile());
        JsonNode questions = spec.get("questions");
        assertThat(questions.size()).isGreaterThanOrEqualTo(30);
        assertThat(kinds(questions)).contains("错别字", "别名", "简繁", "中英混写", "缺字", "多字", "语序");
        for (JsonNode item : questions) {
            String question = item.get("question").asText();
            QuestionRewrite rewrite = rewriter.rewrite(question);
            SchemaLink link = linker.link(rewrite.rewritten());
            for (JsonNode required : item.get("requiredTables")) {
                assertThat(link.tables()).as(item.get("id").asText() + " " + rewrite.rewritten()).contains(required.asText());
            }
            for (JsonNode forbidden : item.get("forbiddenTables")) {
                assertThat(link.tables()).as(item.get("id").asText()).doesNotContain(forbidden.asText());
            }
        }
    }

    private List<String> kinds(JsonNode questions) {
        List<String> kinds = new ArrayList<>();
        for (JsonNode item : questions) {
            String kind = item.get("kind").asText();
            if (!kinds.contains(kind)) {
                kinds.add(kind);
            }
        }
        return kinds;
    }

    private Path questionsPath() {
        Path root = Path.of("tests", "nl2sql", "rewrite-generalization-questions.json");
        if (Files.exists(root)) {
            return root;
        }
        return Path.of("..", "tests", "nl2sql", "rewrite-generalization-questions.json");
    }
}
