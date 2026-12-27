package com.mutidataagent.ask;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class AnswerChallengeTest {

    @Test
    void recognisesTheUnaskedEntity() {
        AnswerChallenge.Challenge challenge = AnswerChallenge.parse(
                "我在对话里没说AC/DC啊，你怎么瞎说，我只问你Aisha Duo这个人是谁");
        assertThat(challenge).isNotNull();
        assertThat(challenge.excluded()).isEqualTo("AC/DC");
    }

    @Test
    void recognisesWhenDidISayThatAsACorrection() {
        AnswerChallenge.Challenge challenge = AnswerChallenge.parse(
                "我什么时候说Miles Davis了？我只问Antônio Carlos Jobim是谁");
        assertThat(challenge).isNotNull();
        assertThat(challenge.excluded()).isEqualTo("Miles Davis");
    }

    @Test
    void whereDidIMentionThatAlsoCounts() {
        AnswerChallenge.Challenge challenge = AnswerChallenge.parse("我哪里提过Aerosmith？");
        assertThat(challenge).isNotNull();
        assertThat(challenge.excluded()).isEqualTo("Aerosmith");
    }

    @Test
    void normalQuestionIsNotAChallenge() {
        assertThat(AnswerChallenge.parse("Aisha Duo这个人是谁")).isNull();
        assertThat(AnswerChallenge.parse("一共有多少位艺术家？")).isNull();
        assertThat(AnswerChallenge.parse("文档没有说明这个问题")).isNull();
        assertThat(AnswerChallenge.parse(null)).isNull();
    }

    @Test
    void genericCorrectionWithoutAnEntityStillCounts() {
        AnswerChallenge.Challenge challenge = AnswerChallenge.parse("你搞错了，重新回答");
        assertThat(challenge).isNotNull();
        assertThat(challenge.excluded()).isNull();
        assertThat(challenge.cause()).isNotBlank();
    }

    @Test
    void previousQuestionSkipsEarlierComplaints() {
        List<ConversationTurn> history = List.of(
                turn("Aisha Duo这个人是谁"),
                turn("我没说AC/DC啊，你怎么瞎说"));
        assertThat(AnswerChallenge.previousQuestion(history)).isEqualTo("Aisha Duo这个人是谁");
    }

    @Test
    void dropMentionsRemovesOnlyTheUnaskedEntity() {
        String answer = "文档里没有 AC/DC 的介绍。\n数据库中只有 Aisha Duo 的名称记录。";
        String cleaned = AnswerChallenge.dropMentions(answer, "AC/DC");
        assertThat(cleaned).doesNotContain("AC/DC");
        assertThat(cleaned).contains("Aisha Duo");
    }

    @Test
    void steeringNamesBothThePriorQuestionAndTheExcludedEntity() {
        String steering = AnswerChallenge.steering("Aisha Duo这个人是谁", "AC/DC");
        assertThat(steering).contains("Aisha Duo这个人是谁");
        assertThat(steering).contains("AC/DC");
    }

    private static ConversationTurn turn(String question) {
        return new ConversationTurn(question, question, Map.of(), null, null, null, null);
    }
}
