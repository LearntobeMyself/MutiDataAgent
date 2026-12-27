package com.mutidataagent.ask;

import com.mutidataagent.nl2sql.Nl2SqlResponse;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class CrossSourceFollowUpTest {

    @Test
    void onlyAQuestionThatAsksForBothSidesNeedsTheDocumentHop() {
        assertThat(CrossSourceFollowUp.needsDocumentAfterSql("一共有多少位艺术家？")).isFalse();
        assertThat(CrossSourceFollowUp.needsDocumentAfterSql("蓝牙音箱的无线距离是多少？")).isFalse();
        assertThat(CrossSourceFollowUp.needsDocumentAfterSql("三人行怎么说？")).isFalse();
        assertThat(CrossSourceFollowUp.needsDocumentAfterSql("艺术家有多少，文档里又怎么说？")).isTrue();
        assertThat(CrossSourceFollowUp.needsDocumentAfterSql(
                "专辑数量最多的艺术家是谁？再根据文档说明引用对他演奏特点的原句。")).isTrue();
    }

    @Test
    void documentQuestionCarriesTheNameReturnedBySql() {
        Nl2SqlResponse sql = new Nl2SqlResponse(
                "谁",
                "SELECT Name FROM Artist",
                List.of(Map.of("Name", (Object) "Iron Maiden")),
                1,
                1,
                null,
                List.of(),
                List.of(),
                null,
                null);

        String question = CrossSourceFollowUp.documentQuestion(
                "专辑数量最多的艺术家是谁？再根据文档说明引用对他演奏特点的原句。",
                sql);

        assertThat(question).isEqualTo("关于Iron Maiden。再根据文档说明引用对他演奏特点的原句。");
    }

    @Test
    void countOnlyRowDoesNotInventAName() {
        Nl2SqlResponse sql = new Nl2SqlResponse(
                "多少",
                "SELECT COUNT(*) AS album_count FROM Album",
                List.of(Map.of("album_count", (Object) 21)),
                1,
                1,
                null,
                List.of(),
                List.of(),
                null,
                null);

        assertThat(CrossSourceFollowUp.names(sql)).isEmpty();
        assertThat(CrossSourceFollowUp.documentQuestion("艺术家有多少，文档里又怎么说？", sql))
                .isEqualTo("文档里又怎么说？");
    }
}
