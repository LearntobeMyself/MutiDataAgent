package com.mutidataagent.ask;

import com.mutidataagent.nl2sql.Nl2SqlResponse;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class FactBinderTest {

    @Test
    void sqlNumberIsBoundToItsRow() {
        Nl2SqlResponse sql = sql(List.of(Map.of("album_count", (Object) 21)));

        List<FactBinding> bindings = FactBinder.bindings("共有 21 张专辑。", sql, "");

        assertThat(bindings).hasSize(1);
        assertThat(bindings.get(0).answerSpan()).isEqualTo("21");
        assertThat(bindings.get(0).sourceType()).isEqualTo("SQL");
        assertThat(bindings.get(0).sourceRef()).isEqualTo("行1");
        assertThat(bindings.get(0).supported()).isTrue();
    }

    @Test
    void ragNumberIsBoundToDocument() {
        List<FactBinding> bindings = FactBinder.bindings("手册写道共 21 张。", sql(List.of()), "手册写道共 21 张。");

        assertThat(bindings).allMatch(b -> b.supported() && "RAG".equals(b.sourceType()));
    }

    @Test
    void inventedNumberIsUnsupported() {
        Nl2SqlResponse sql = sql(List.of(Map.of("album_count", (Object) 21)));

        List<FactBinding> bindings = FactBinder.bindings("共有 99 张专辑。", sql, "文档里没有这个数字");

        assertThat(bindings).anyMatch(b -> !b.supported());
        assertThat(FactBinder.supportsSuccess("共有 99 张专辑。", sql, "文档里没有这个数字")).isFalse();
    }

    @Test
    void sqlEntityIsBoundWhenItAppearsInAnswer() {
        Nl2SqlResponse sql = sql(List.of(Map.of("Name", (Object) "Iron Maiden")));

        List<FactBinding> bindings = FactBinder.bindings("Iron Maiden 的销售额是 980。", sql, "");

        assertThat(bindings).anyMatch(b -> b.answerSpan().equals("Iron Maiden") && b.sourceType().equals("SQL"));
    }

    @Test
    void supportsSuccessHoldsWhenEveryFactBinds() {
        Nl2SqlResponse sql = sql(List.of(Map.of("Name", (Object) "Iron Maiden", "total_sales", (Object) 980)));

        assertThat(FactBinder.supportsSuccess("Iron Maiden 的销售额是 980。", sql, "")).isTrue();
    }

    @Test
    void emptyAnswerHasNoBindingsAndIsSupported() {
        assertThat(FactBinder.bindings(null, sql(List.of()), "")).isEmpty();
        assertThat(FactBinder.supportsSuccess("", null, null)).isTrue();
    }

    private static Nl2SqlResponse sql(List<Map<String, Object>> rows) {
        return new Nl2SqlResponse("", "SELECT 1", rows, rows.size(), 1, null, List.of(), List.of(), null, null);
    }
}