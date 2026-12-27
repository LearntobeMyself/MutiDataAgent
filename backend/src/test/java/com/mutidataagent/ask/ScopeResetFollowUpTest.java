package com.mutidataagent.ask;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * 「我说的是…」这类改口径追问，必须能接住上一问的实体与指标，
 * 而不是直接掉进澄清。
 */
class ScopeResetFollowUpTest {

    private static ConversationTurn turn(String question) {
        return new ConversationTurn(question, question, Map.of(), "SELECT 1", null, null, null);
    }

    @Test
    void scopeAllWithEntityKeepsPreviousMetric() {
        List<ConversationTurn> history = List.of(turn("姓氏是 Duffy 的员工有多少位？"));
        assertThat(FollowUpResolver.resolve("我说的是所有的员工里", history))
                .isEqualTo("所有的员工有多少位？");
    }

    @Test
    void scopeAllWithoutEntityFallsBackToPreviousEntity() {
        List<ConversationTurn> history = List.of(turn("姓氏是 Duffy 的员工有多少位？"));
        assertThat(FollowUpResolver.resolve("我说的是全部", history))
                .isEqualTo("所有的员工有多少位？");
    }

    @Test
    void bareScopeAllAlsoWorks() {
        List<ConversationTurn> history = List.of(turn("2023 年的发票总额是多少？"));
        assertThat(FollowUpResolver.resolve("全部的", history))
                .isEqualTo("所有的发票总额是多少？");
    }

    @Test
    void completeQuestionIsLeftAlone() {
        String q = "所有的员工有多少位？";
        List<ConversationTurn> history = List.of(turn("姓氏是 Duffy 的员工有多少位？"));
        assertThat(FollowUpResolver.resolve(q, history)).isEqualTo(q);
    }

    @Test
    void priorResultSetIsNotHijacked() {
        String q = "我说的是刚才找出来的那10个";
        List<ConversationTurn> history = List.of(turn("专辑数量最多的前十位艺术家是谁？"));
        assertThat(FollowUpResolver.resolve(q, history)).isNotEqualTo("所有的艺术家？");
    }

    @Test
    void noHistoryReturnsQuestionUnchanged() {
        assertThat(FollowUpResolver.resolve("我说的是全部", List.of())).isEqualTo("我说的是全部");
    }

    @Test
    void previousWithoutMetricIsNotRewritten() {
        List<ConversationTurn> history = List.of(turn("梅雨季防潮要放入什么？"));
        assertThat(FollowUpResolver.resolve("我说的是全部", history)).isEqualTo("我说的是全部");
    }
}
