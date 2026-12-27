package com.mutidataagent.ask;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class EntityProfileTest {

    @Test
    void identityQuestionNamesTheSubject() {
        assertThat(EntityProfile.identitySubject("Aisha Duo这个人是谁")).isEqualTo("Aisha Duo");
        assertThat(EntityProfile.identitySubject("Aisha Duo是谁")).isEqualTo("Aisha Duo");
        assertThat(EntityProfile.identitySubject("Audioslave是什么乐队")).isEqualTo("Audioslave");
    }

    @Test
    void nonIdentityQuestionsAreNotProfiled() {
        assertThat(EntityProfile.identitySubject("Aisha Duo有多少张专辑")).isNull();
        assertThat(EntityProfile.identitySubject("摇滚类型的艺术家有哪些？")).isNull();
        assertThat(EntityProfile.identitySubject("这个人是谁")).isNull();
        assertThat(EntityProfile.identitySubject(null)).isNull();
    }

    @Test
    void onlyDocumentAbsenceCountsAsMissingDescription() {
        assertThat(EntityProfile.saysOnlyDocumentMissing(
                "文档中没有关于 Aisha Duo 的介绍，因此无法说明这个人是谁。")).isTrue();
        assertThat(EntityProfile.saysOnlyDocumentMissing("证据不足，文档没有直接回答这个问题")).isTrue();
        assertThat(EntityProfile.saysOnlyDocumentMissing(
                "Aisha Duo 在 Artist 表里，共 1 张专辑、2 首曲目。")).isFalse();
        assertThat(EntityProfile.saysOnlyDocumentMissing("")).isFalse();
    }

    /** 关键措辞：先说库里确实有，再说文档没有介绍。 */
    @Test
    void composedAnswerSeparatesLibraryHitFromMissingDescription() {
        EntityProfile.Hit hit = new EntityProfile.Hit("Aisha Duo", "艺术家", "Artist",
                List.of(new EntityProfile.Fact("专辑", 1), new EntityProfile.Fact("曲目", 2)));

        String answer = EntityProfile.compose(hit);

        assertThat(answer).contains("数据库里确实有这位艺术家「Aisha Duo」（Artist 表）");
        assertThat(answer).contains("专辑 1 张");
        assertThat(answer).contains("曲目 2 首");
        assertThat(answer).contains("已入库的文档中没有关于这位艺术家的介绍");
        // 不能出现「没有这个人 / 无法确认这个人」这类否认存在的话。
        assertThat(answer).doesNotContain("无法确认这个人");
        assertThat(answer).doesNotContain("没有这个人");
    }

    @Test
    void composedAnswerWorksWithoutCounts() {
        EntityProfile.Hit hit = new EntityProfile.Hit("Nancy Edwards", "员工", "Employee", List.of());
        String answer = EntityProfile.compose(hit);
        assertThat(answer).contains("数据库里确实有这位员工「Nancy Edwards」（Employee 表）");
        assertThat(answer).contains("已入库的文档中没有关于这位员工的介绍");
    }
}
