package com.mutidataagent.rag.query;

import com.mutidataagent.rag.store.RetrievedChunk;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class FormulaCalculatorTest {

    @Test
    void evaluatesANamedFormulaFromOneParagraph() {
        String text = "样本库折扣说明。原价 = 80。折扣 = 0.25。实付 = 原价 * (1 - 折扣)。";
        FormulaCalculator.Calculation calculation = FormulaCalculator.calculate("根据文档，实付是多少？", text).orElseThrow();

        assertThat(calculation.name()).isEqualTo("实付");
        assertThat(calculation.expression()).isEqualTo("原价 * (1 - 折扣)");
        assertThat(calculation.parameters()).containsEntry("原价", new BigDecimal("80"));
        assertThat(calculation.parameters()).containsEntry("折扣", new BigDecimal("0.25"));
        assertThat(calculation.value()).isEqualByComparingTo("60");
        assertThat(calculation.plainValue()).isEqualTo("60");
    }

    @Test
    void readsParametersFromSeparateParagraphsAndATableCell() {
        String text = """
                仓储备件结算。数量 = 8。
                仓储备件结算。税率 = 0.1。
                仓储备件结算备件 | 记录 | 记录 = 单价=12
                仓储备件结算。加项 = 数量 + 单价。减项 = 单价 - 数量。乘积 = 单价 * 数量。比值 = 单价 / 数量。括号价 = (单价 + 数量) * 税率。缺项 = 单价 * 运费。
                """;

        assertThat(value(text, "加项是多少？")).isEqualTo("20");
        assertThat(value(text, "减项是多少？")).isEqualTo("4");
        assertThat(value(text, "乘积是多少？")).isEqualTo("96");
        assertThat(value(text, "比值是多少？")).isEqualTo("1.5");
        FormulaCalculator.Calculation parentheses = FormulaCalculator.calculate("括号价是多少？", text).orElseThrow();
        assertThat(parentheses.expression()).isEqualTo("(单价 + 数量) * 税率");
        assertThat(parentheses.parameters()).containsKeys("单价", "数量", "税率");
        assertThat(parentheses.plainValue()).isEqualTo("2");
        assertThat(FormulaCalculator.calculate("缺项是多少？", text)).isEmpty();
    }

    private static String value(String text, String question) {
        return FormulaCalculator.calculate(question, text).orElseThrow().plainValue();
    }

    @Test
    void doesNotMixParametersAcrossDocuments() {
        // 同名变量拆在两张文档里：原价 在 A，折扣/实付 在 B。跨文档不能拼起来算。
        List<RetrievedChunk> chunks = List.of(
                chunk("doc-A", "", "原价 = 80。"),
                chunk("doc-B", "", "折扣 = 0.25。实付 = 原价 * (1 - 折扣)。"));
        assertThat(FormulaCalculator.calculate("实付是多少？", chunks)).isEmpty();
    }

    @Test
    void computesOnlyWhenFormulaAndParametersShareDocumentAndSection() {
        List<RetrievedChunk> chunks = List.of(
                chunk("doc-A", "结算", "数量 = 8。税率 = 0.1。"),
                chunk("doc-A", "结算", "加项 = 数量 + 单价。"),
                chunk("doc-A", "结算", "单价 = 12。"));
        assertThat(FormulaCalculator.calculate("加项是多少？", chunks))
                .get()
                .extracting(FormulaCalculator.Calculation::plainValue)
                .isEqualTo("20");
    }

    @Test
    void sameSectionAcrossDifferentDocumentsIsStillSeparate() {
        // 同名变量分属不同文档但章节相同，也不得合并。
        List<RetrievedChunk> chunks = List.of(
                chunk("doc-A", "税率", "税率 = 0.1。"),
                chunk("doc-B", "税率", "数量 = 8。单价 = 12。括号价 = (单价 + 数量) * 税率。"));
        assertThat(FormulaCalculator.calculate("括号价是多少？", chunks)).isEmpty();
    }

    @Test
    void differentSectionsInTheSameDocumentAreSeparate() {
        // 同一文档、不同章节里的同名变量不能跨章节拼接。
        List<RetrievedChunk> chunks = List.of(
                chunk("doc-A", "第一章", "单价 = 12。"),
                chunk("doc-A", "第二章", "数量 = 8。减项 = 单价 - 数量。"));
        assertThat(FormulaCalculator.calculate("减项是多少？", chunks)).isEmpty();
    }

    private static RetrievedChunk chunk(String documentId, String section, String content) {
        return new RetrievedChunk("id", documentId, "doc", 1, section, content, 0.0, Map.of());
    }

    @Test
    void doesNotTreatLayoutNotationAsAFormula() {
        assertThat(FormulaCalculator.calculate("E 是多少？", "E=mc^2")).isEmpty();
        assertThat(FormulaCalculator.calculate("实付是多少？", "实付＝80×0.75")).isEmpty();
        assertThat(FormulaCalculator.calculate("结果是多少？", "\\frac{a}{b}")).isEmpty();
    }

    @Test
    void skipsTextThatDoesNotNameTheFormula() {
        String text = "原价 = 80。折扣 = 0.25。实付 = 原价 * (1 - 折扣)。";
        assertThat(FormulaCalculator.calculate("一共有多少位艺术家？", text)).isEmpty();
        assertThat(FormulaCalculator.calculate("实付是多少？", "这里没有等号。")).isEmpty();
        String withNeighbors = text + "\n样本库供应商说明。送货前要预约。";
        assertThat(FormulaCalculator.calculate("根据文档，样本库折扣说明里的实付是多少？", withNeighbors))
                .get()
                .extracting(FormulaCalculator.Calculation::plainValue)
                .isEqualTo("60");
    }
}
