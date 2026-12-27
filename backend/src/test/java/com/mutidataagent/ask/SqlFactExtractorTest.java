package com.mutidataagent.ask;

import com.mutidataagent.nl2sql.Nl2SqlResponse;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class SqlFactExtractorTest {

    @Test
    void countMetricCarriesValueAndNoEntity() {
        Nl2SqlResponse sql = sql(List.of(Map.of("album_count", (Object) 21)));

        List<SqlFact> facts = SqlFactExtractor.facts(sql, "一共有多少张专辑？");

        assertThat(facts).hasSize(1);
        SqlFact fact = facts.get(0);
        assertThat(fact.metric()).isEqualTo("数量");
        assertThat(fact.value()).isEqualTo(21);
        assertThat(fact.unit()).isEmpty();
        assertThat(fact.entity()).isNull();
        assertThat(fact.rowRef()).isEqualTo("行1");
    }

    @Test
    void amountMetricCarriesYuanUnit() {
        Nl2SqlResponse sql = sql(List.of(Map.of("total_sales", (Object) 12500.5)));

        List<SqlFact> facts = SqlFactExtractor.facts(sql, "总销售额是多少？");

        assertThat(facts).hasSize(1);
        assertThat(facts.get(0).metric()).isEqualTo("金额");
        assertThat(facts.get(0).unit()).isEqualTo("元");
    }

    @Test
    void growthMetricCarriesPercentUnit() {
        Nl2SqlResponse sql = sql(List.of(Map.of("yoy_growth", (Object) 33.3)));

        List<SqlFact> facts = SqlFactExtractor.facts(sql, "同比增速是多少？");

        assertThat(facts).hasSize(1);
        assertThat(facts.get(0).metric()).isEqualTo("增长率");
        assertThat(facts.get(0).unit()).isEqualTo("%");
    }

    @Test
    void rankMetricCarriesPlaceUnit() {
        Nl2SqlResponse sql = sql(List.of(Map.of("rank", (Object) 3)));

        List<SqlFact> facts = SqlFactExtractor.facts(sql, "这件专辑排第几？");

        assertThat(facts).hasSize(1);
        assertThat(facts.get(0).metric()).isEqualTo("排名");
        assertThat(facts.get(0).unit()).isEqualTo("名");
    }

    @Test
    void entityAndTimeRangeAttachToEveryMetricInTheRow() {
        Nl2SqlResponse sql = sql(List.of(Map.of(
                "Name", (Object) "Iron Maiden",
                "InvoiceYear", (Object) 2024,
                "total_sales", (Object) 980)));

        List<SqlFact> facts = SqlFactExtractor.facts(sql, "2024年Iron Maiden的销售额是多少？");

        // InvoiceYear is a time dimension (captured as timeRange), total_sales is the metric.
        assertThat(facts).hasSize(1);
        SqlFact sales = facts.get(0);
        assertThat(sales.metric()).isEqualTo("金额");
        assertThat(sales.entity()).isEqualTo("Iron Maiden");
        assertThat(sales.timeRange()).isEqualTo("2024");
        assertThat(sales.value()).isEqualTo(980);
        assertThat(sales.rowRef()).isEqualTo("行1");
    }

    @Test
    void nameOnlyRowStillEmitsAnEntityFact() {
        Nl2SqlResponse sql = sql(List.of(Map.of("Name", (Object) "Iron Maiden")));

        List<SqlFact> facts = SqlFactExtractor.facts(sql, "哪位艺术家？");

        assertThat(facts).hasSize(1);
        SqlFact fact = facts.get(0);
        assertThat(fact.metric()).isNull();
        assertThat(fact.value()).isNull();
        assertThat(fact.entity()).isEqualTo("Iron Maiden");
    }

    @Test
    void emptyRowsProduceNoFacts() {
        assertThat(SqlFactExtractor.facts(sql(List.of()), "多少？")).isEmpty();
    }

    private static Nl2SqlResponse sql(List<Map<String, Object>> rows) {
        return new Nl2SqlResponse("", "SELECT 1", rows, rows.size(), 1, null, List.of(), List.of(), null, null);
    }
}