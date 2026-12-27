package com.mutidataagent.ask;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class FaithfulQuestionGuardTest {

    @Test
    @DisplayName("多轮里把「专辑/曲目」改写成「客户/发票」要回退原句")
    void restoresWhenObjectReplaced() {
        String original = "哪张专辑包含的曲目最多";
        String rewritten = "客户 Astrid Gruber 的发票总额最多是多少？";

        assertThat(FaithfulQuestionGuard.drifted(original, rewritten)).isTrue();
        assertThat(FaithfulQuestionGuard.restore(original, rewritten)).isEqualTo(original);
    }

    @Test
    @DisplayName("把代词换成人名属于合法改写，不拦")
    void keepsPronounResolution() {
        assertThat(FaithfulQuestionGuard.restore("他们有多少首曲目？", "AC/DC 有多少首曲目？"))
                .isEqualTo("AC/DC 有多少首曲目？");
    }

    @Test
    @DisplayName("补时间与对象属于合法改写，不拦")
    void keepsSlotFilling() {
        assertThat(FaithfulQuestionGuard.restore("增长率是多少", "2024 年相对 2023 年的发票总额增长率是多少"))
                .isEqualTo("2024 年相对 2023 年的发票总额增长率是多少");
    }

    @Test
    @DisplayName("改口径追问的对象仍在，不拦")
    void keepsScopeReset() {
        assertThat(FaithfulQuestionGuard.restore("我说的是所有艺术家一共有多少位？", "一共有多少位艺术家？"))
                .isEqualTo("一共有多少位艺术家？");
    }

    @Test
    @DisplayName("原句有多个对象、改写只留一个仍然放行")
    void keepsPartialObjects() {
        String rewritten = "AC/DC 有多少首曲目？";
        assertThat(FaithfulQuestionGuard.restore("AC/DC 有多少张专辑，他们有多少首曲目？", rewritten))
                .isEqualTo(rewritten);
    }

    @Test
    @DisplayName("原句没有业务对象词时不做判断")
    void skipsWhenNoObject() {
        assertThat(FaithfulQuestionGuard.restore("我说的是全部", "一共有多少位艺术家？"))
                .isEqualTo("一共有多少位艺术家？");
    }

    @Test
    @DisplayName("同义写法算同一个对象，不误判")
    void synonymsAreSameObject() {
        assertThat(FaithfulQuestionGuard.restore("有多少张唱片", "how many albums are there?"))
                .isEqualTo("how many albums are there?");
    }

    @Test
    @DisplayName("空值不抛异常")
    void handlesNullAndBlank() {
        assertThat(FaithfulQuestionGuard.restore(null, "x")).isEqualTo("x");
        assertThat(FaithfulQuestionGuard.restore("x", " ")).isEqualTo(" ");
        assertThat(FaithfulQuestionGuard.restore("同一句", "同一句")).isEqualTo("同一句");
    }
}
