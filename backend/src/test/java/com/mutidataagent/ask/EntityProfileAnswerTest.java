package com.mutidataagent.ask;

import com.mutidataagent.intent.IntentType;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class EntityProfileAnswerTest {

    private static final EntityProfile.Hit AISHA = new EntityProfile.Hit("Aisha Duo", "艺术家", "Artist",
            List.of(new EntityProfile.Fact("专辑", 1), new EntityProfile.Fact("曲目", 2)));

    @Test
    void documentOnlyRefusalIsReplacedByTheLibraryFact() {
        EntityProfileAnswer answer = new EntityProfileAnswer((catalog, name) -> AISHA);

        EntityProfileAnswer.Outcome outcome = answer.applyIfNeeded(
                "Aisha Duo这个人是谁", "chinook", refusal());

        assertThat(outcome.hit()).isNotNull();
        assertThat(outcome.response().answer())
                .contains("数据库里确实有这位艺术家「Aisha Duo」")
                .contains("专辑 1 张")
                .doesNotContain("无法说明这个人是谁");
        assertThat(outcome.response().reason()).isEqualTo(EntityProfile.REASON);
        assertThat(names(outcome.response().route())).containsExactly("RAG", "Entity Profile", "Final Answer");
    }

    @Test
    void aSubstantiveAnswerIsNeverOverwritten() {
        EntityProfileAnswer answer = new EntityProfileAnswer((catalog, name) -> AISHA);

        EntityProfileAnswer.Outcome outcome = answer.applyIfNeeded(
                "Aisha Duo这个人是谁", "chinook", withAnswer("Aisha Duo 是一支二重奏组合，资料第3页有介绍。"));

        assertThat(outcome.hit()).isNull();
        assertThat(outcome.response().answer()).contains("二重奏组合");
    }

    @Test
    void aNonIdentityQuestionIsNotProfiled() {
        EntityProfileAnswer answer = new EntityProfileAnswer((catalog, name) -> AISHA);

        EntityProfileAnswer.Outcome outcome = answer.applyIfNeeded("Aisha Duo有多少张专辑", "chinook", refusal());

        assertThat(outcome.hit()).isNull();
        assertThat(outcome.response().answer()).contains("文档中没有");
    }

    @Test
    void anEntityMissingFromTheLibraryLeavesTheAnswerAlone() {
        EntityProfileAnswer answer = new EntityProfileAnswer((catalog, name) -> null);

        EntityProfileAnswer.Outcome outcome = answer.applyIfNeeded("Ghost Band这个人是谁", "chinook", refusal());

        assertThat(outcome.hit()).isNull();
        assertThat(outcome.response().reason()).isNotEqualTo(EntityProfile.REASON);
    }

    @Test
    void aLookupFailureNeverBreaksTheTurn() {
        EntityProfileAnswer answer = new EntityProfileAnswer((catalog, name) -> {
            throw new IllegalStateException("db down");
        });

        EntityProfileAnswer.Outcome outcome = answer.applyIfNeeded("Aisha Duo这个人是谁", "chinook", refusal());

        assertThat(outcome.hit()).isNull();
        assertThat(outcome.response().answer()).contains("文档中没有");
    }

    private static List<String> names(List<RouteStep> route) {
        return route == null ? List.of() : route.stream().map(RouteStep::name).toList();
    }

    private static AskResponse refusal() {
        return withAnswer("文档中没有关于 Aisha Duo 的介绍，因此无法说明这个人是谁。现有资料不足以回答。");
    }

    private static AskResponse withAnswer(String text) {
        return new AskResponse(
                "Aisha Duo这个人是谁",
                IntentType.RAG,
                "rag",
                1.0,
                text,
                null,
                List.of(
                        new RouteStep("RAG", "SUCCESS", Map.of()),
                        new RouteStep("Final Answer", "SUCCESS", Map.of())),
                List.of(),
                null,
                "session-1",
                List.of());
    }
}
