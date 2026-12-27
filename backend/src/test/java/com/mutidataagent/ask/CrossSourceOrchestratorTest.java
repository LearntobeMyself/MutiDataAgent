package com.mutidataagent.ask;

import com.mutidataagent.nl2sql.Nl2SqlResponse;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class CrossSourceOrchestratorTest {

    @Test
    void isCrossSourceRequiresBothDocumentHopAndStructuredStatistic() {
        assertThat(CrossSourceOrchestrator.isCrossSource("总销量有多少？再根据文档说明退货政策。")).isTrue();
        assertThat(CrossSourceOrchestrator.isCrossSource("文档里写了什么？")).isFalse();
        assertThat(CrossSourceOrchestrator.isCrossSource("一共有多少张专辑？")).isFalse();
    }

    @Test
    void mustRejectRagOnlyBeforeSqlSucceeds() {
        assertThat(CrossSourceOrchestrator.mustRejectRag("销售额有多少？并结合文档说明。", false)).isTrue();
        assertThat(CrossSourceOrchestrator.mustRejectRag("销售额有多少？并结合文档说明。", true)).isFalse();
        assertThat(CrossSourceOrchestrator.mustRejectRag("文档里写了什么？", false)).isFalse();
    }

    @Test
    void initialStateIsClarificationForBlankAndSqlPendingOtherwise() {
        assertThat(CrossSourceOrchestrator.initialState(null)).isEqualTo(CrossSourceState.NEEDS_CLARIFICATION);
        assertThat(CrossSourceOrchestrator.initialState("  ")).isEqualTo(CrossSourceState.NEEDS_CLARIFICATION);
        assertThat(CrossSourceOrchestrator.initialState("销售额有多少？")).isEqualTo(CrossSourceState.SQL_PENDING);
    }

    @Test
    void sqlAndRagTransitionsAreDeterministic() {
        assertThat(CrossSourceOrchestrator.onSql(true)).isEqualTo(CrossSourceState.SQL_SUCCEEDED);
        assertThat(CrossSourceOrchestrator.onSql(false)).isEqualTo(CrossSourceState.FAILED);
        assertThat(CrossSourceOrchestrator.onRag(true)).isEqualTo(CrossSourceState.RAG_SUCCEEDED);
        assertThat(CrossSourceOrchestrator.onRag(false)).isEqualTo(CrossSourceState.PARTIAL_SUCCESS);
    }

    @Test
    void documentQuestionCarriesSqlEntityAndMetric() {
        Nl2SqlResponse sql = sql(List.of(Map.of("Name", (Object) "Iron Maiden", "total_sales", (Object) 980)));

        String question = CrossSourceOrchestrator.documentQuestion(
                "Iron Maiden 的销售额是多少？并根据文档说明。", sql);

        assertThat(question).contains("Iron Maiden").contains("金额980元");
    }

    @Test
    void metricClauseUsesIntegerAndPercentForms() {
        Nl2SqlResponse sql = sql(List.of(Map.of("yoy_growth", (Object) 33.3, "album_count", (Object) 21)));

        String clause = CrossSourceOrchestrator.metricClause(sql, "同比增长多少？");

        assertThat(clause).contains("增长率33.3%").contains("数量21");
    }

    private static Nl2SqlResponse sql(List<Map<String, Object>> rows) {
        return new Nl2SqlResponse("", "SELECT 1", rows, rows.size(), 1, null, List.of(), List.of(), null, null);
    }
}