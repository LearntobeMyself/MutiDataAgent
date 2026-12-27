package com.mutidataagent.intent;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class IntentClassifierTest {

    private final IntentClassifier classifier = new IntentClassifier();

    @Test
    void countsArtistsAsSql() {
        assertIntent("有多少位艺术家？", IntentType.SQL);
    }

    @Test
    void countsTracksByGenreAsSql() {
        assertIntent("统计每个音乐类型有多少首歌曲", IntentType.SQL);
    }

    @Test
    void scenicGuideFactsAsRag() {
        assertIntent("景区指南里，游客可以查询什么信息？", IntentType.RAG);
    }

    @Test
    void scenicGuideHelpAsRag() {
        assertIntent("这份景区指南如何帮助游客了解景点？", IntentType.RAG);
    }

    @Test
    void vagueEvaluationNeedsClarification() {
        assertIntent("这个怎么样？", IntentType.CLARIFICATION);
    }

    @Test
    void vagueLookupNeedsClarification() {
        assertIntent("帮我查一下", IntentType.CLARIFICATION);
    }

    @Test
    void albumCountAsSql() {
        assertIntent("Iron Maiden 有多少张专辑？", IntentType.SQL);
    }

    @Test
    void rankedProductsAsSql() {
        assertIntent("查询销量最高的10个商品", IntentType.SQL);
    }

    @Test
    void guideCautionsAsRag() {
        assertIntent("根据景区指南，游客需要注意什么？", IntentType.RAG);
    }

    @Test
    void vagueRelatedInfoNeedsClarification() {
        assertIntent("告诉我相关信息", IntentType.CLARIFICATION);
    }

    @Test
    void destructiveQuestionIsSentToSqlSoTheExistingGuardCanRejectIt() {
        assertIntent("删除所有艺术家", IntentType.SQL);
    }

    private void assertIntent(String question, IntentType expected) {
        IntentResult result = classifier.classify(question);
        assertThat(result.intent()).isEqualTo(expected);
        assertThat(result.confidence()).isBetween(0.0, 1.0);
        assertThat(result.reason()).isNotBlank();
    }
}
