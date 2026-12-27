package com.mutidataagent.nl2sql;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

class DefinedYearlyGrowthTest {

    private static final String FORMULA =
            "增长率是多少？对象是全部发票总额。2024年相对2023年，增长率等于两年总额之差除以2023年总额";

    @Test
    void appendsTheRateDefinedByTheQuestion() {
        List<Map<String, Object>> rows = List.of(
                Map.of("year", 2024, "total", 477.53),
                Map.of("year", 2023, "total", 469.58));

        List<Map<String, Object>> appended = DefinedYearlyGrowth.append(FORMULA, rows);

        assertThat(appended).hasSize(3);
        assertThat(((Number) appended.get(2).get("GrowthRate")).doubleValue()).isCloseTo(1.693002, within(0.0001));
        assertThat(appended.get(0)).containsEntry("total", 477.53);
    }

    @Test
    void leavesAPlainYearlyTotalUntouched() {
        List<Map<String, Object>> rows = List.of(
                Map.of("year", 2024, "total", 477.53),
                Map.of("year", 2023, "total", 469.58));

        assertThat(DefinedYearlyGrowth.append("2023年和2024年的发票总额分别是多少", rows)).isSameAs(rows);
    }

    @Test
    void leavesAnExistingGrowthColumnUntouched() {
        List<Map<String, Object>> rows = List.of(
                Map.of("year", 2024, "GrowthRate", 1.693002),
                Map.of("year", 2023, "total", 469.58));

        assertThat(DefinedYearlyGrowth.append(FORMULA, rows)).isSameAs(rows);
    }

    @Test
    void sqlQuestionKeepsTheUserFormula() {
        String user = FORMULA;
        String paraphrase = "2023年和2024年全部发票总额分别是多少？";

        assertThat(DefinedYearlyGrowth.questionForSql(user, paraphrase)).isEqualTo(user);
        assertThat(DefinedYearlyGrowth.questionForSql(user, user)).isEqualTo(user);
        assertThat(DefinedYearlyGrowth.questionForSql("有多少位艺术家？", paraphrase)).isEqualTo(paraphrase);
    }

    @Test
    void doesNotDivideByAZeroBase() {
        List<Map<String, Object>> rows = List.of(
                Map.of("year", 2024, "total", 10),
                Map.of("year", 2023, "total", 0));

        assertThat(DefinedYearlyGrowth.append(FORMULA, rows)).isSameAs(rows);
    }
}
