package com.mutidataagent.nl2sql.schema;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class UnknownFieldCheckerTest {

    private final SchemaCatalog catalog = new SchemaCatalog();
    private final SchemaLinker linker = new SchemaLinker(catalog);
    private final UnknownFieldChecker checker = new UnknownFieldChecker();

    @Test
    void rejectsEmailThatIsNotInSchema() {
        SchemaLink link = linker.link("艺术家的邮箱是什么");
        String message = checker.missingFieldMessage("艺术家的邮箱是什么", link, catalog);
        assertThat(message).isEqualTo("当前数据库中没有找到“艺术家邮箱”对应的字段，无法回答该问题。");
    }

    @Test
    void definedGrowthIsNotBlockedByTrend() {
        String question = "销售额的趋势是什么？2024年相对2023年，按全部发票总额计算增长率";
        SchemaLink link = linker.link(question);
        assertThat(link.tables()).isNotEmpty();
        assertThat(checker.missingFieldMessage(question, link, catalog)).isNull();
    }

    @Test
    void trendWithoutAMeasureStillReportsTheMissingField() {
        String question = "销售额的趋势是什么";
        SchemaLink link = linker.link(question);
        assertThat(link.tables()).isNotEmpty();
        assertThat(checker.missingFieldMessage(question, link, catalog))
                .isEqualTo("当前数据库中没有找到“销售额趋势”对应的字段，无法回答该问题。");
    }

    @Test
    void allowsNameThatExistsOnArtist() {
        String question = "艺术家的名字是什么";
        SchemaLink link = linker.link(question);
        assertThat(checker.missingFieldMessage(question, link, catalog)).isNull();
    }

    @Test
    void rankingTwoFactsIsNotAMissingColumn() {
        String question = "按账单销售总额最高的国家及金额是什么？";
        SchemaLink link = linker.link(question);
        assertThat(link.tables()).isNotEmpty();
        assertThat(checker.missingFieldMessage(question, link, catalog)).isNull();
    }
}
