package com.mutidataagent.ask;

import com.mutidataagent.intent.IntentType;
import com.mutidataagent.nl2sql.Nl2SqlResponse;
import com.mutidataagent.tool.ToolResult;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class GrowthRateAnswerNoteTest {

    @Test
    void appendsNoteWhenGrowthRateIsExtreme() {
        Nl2SqlResponse sql = sampleSql(List.of(Map.of("Name", "Iron Maiden", "growth_rate", 3300.0)));
        AskResponse response = response("Iron Maiden：+3300.00%", sql);

        String answered = GrowthRateAnswerNote.appendIfNeeded(response.answer(), response);

        assertThat(answered).contains("Iron Maiden：+3300.00%");
        assertThat(answered).contains("曲目开票");
        assertThat(answered).contains("基期");
        assertThat(GrowthRateAnswerNote.toolHint(sql)).contains("曲目开票");
    }

    @Test
    void skipsWhenNoGrowthColumn() {
        Nl2SqlResponse sql = sampleSql(List.of(Map.of("Name", "AC/DC", "cnt", 12)));
        AskResponse response = response("一共 12 位。", sql);

        assertThat(GrowthRateAnswerNote.appendIfNeeded(response.answer(), response))
                .isEqualTo("一共 12 位。");
        assertThat(GrowthRateAnswerNote.toolHint(sql)).isEmpty();
    }

    @Test
    void doesNotDuplicateWhenAlreadyExplained() {
        Nl2SqlResponse sql = sampleSql(List.of(Map.of("growth_rate", 700.0)));
        String answer = "增长很高。\n\n说明：销售额为曲目开票联表汇总，基期很小时会被放大。";
        AskResponse response = response(answer, sql);

        assertThat(GrowthRateAnswerNote.appendIfNeeded(answer, response)).isEqualTo(answer);
    }

    private static Nl2SqlResponse sampleSql(List<Map<String, Object>> rows) {
        return new Nl2SqlResponse(
                "q",
                "SELECT 1",
                rows,
                rows.size(),
                1L,
                null,
                List.of("Artist", "Invoice"),
                List.of(),
                null,
                null);
    }

    private static AskResponse response(String answer, Nl2SqlResponse sql) {
        return new AskResponse(
                "增长率",
                IntentType.SQL,
                "ok",
                1.0,
                answer,
                sql,
                List.of(),
                List.of(new ToolResult("sql", true, sql, null)),
                null,
                null,
                null);
    }
}