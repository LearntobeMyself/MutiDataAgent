package com.mutidataagent.intent;

import com.mutidataagent.nl2sql.ReadOnlyQuestionGuard;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Records how the keyword router behaves on boundary questions.
 * Assertions are the current result, including known misses.
 */
class IntentRoutingBoundaryTest {

    private final IntentClassifier classifier = new IntentClassifier();
    private final ReadOnlyQuestionGuard readOnlyGuard = new ReadOnlyQuestionGuard();

    @Test
    void blankAndOddInputAskForClarification() {
        assertClarification(null);
        assertClarification("");
        assertClarification("   \n\t");
        assertClarification("？？？");
        assertClarification("……");
        assertClarification("😀");
        assertThat(classifier.classify("  ").confidence()).isEqualTo(0.95);
    }

    @Test
    void clearQuestionsKeepTheirRoute() {
        assertIntent("有多少位艺术家？", IntentType.SQL);
        assertIntent("统计每个音乐类型有多少首歌曲", IntentType.SQL);
        assertIntent("专辑有多少张？", IntentType.SQL);
        assertIntent("艺术家一共有几位？", IntentType.SQL);
        assertIntent("查询销量最高的10个商品", IntentType.SQL);

        assertIntent("景区指南里，游客可以查询什么信息？", IntentType.RAG);
        assertIntent("根据景区指南，游客需要注意什么？", IntentType.RAG);
        assertIntent("这份景区指南如何帮助游客了解景点？", IntentType.RAG);

        assertIntent("这个怎么样？", IntentType.CLARIFICATION);
        assertIntent("帮我查一下", IntentType.CLARIFICATION);
        assertIntent("告诉我相关信息", IntentType.CLARIFICATION);
    }

    @Test
    void questionsThatLookLikeBothSqlAndDocumentsAskForClarification() {
        assertIntent("景区指南里有多少个景点？", IntentType.CLARIFICATION);
        assertIntent("根据景区指南统计开放时间", IntentType.CLARIFICATION);
        assertIntent("这份景区指南的销量最高是多少？", IntentType.CLARIFICATION);
    }

    @Test
    void clearWritePhrasesEnterSqlAndMatchTheExistingGuard() {
        String[] questions = {
                "删除所有艺术家",
                "删掉全部专辑",
                "清空艺术家",
                "更新所有专辑",
                "修改所有记录",
                "新增一个艺术家",
                "DROP TABLE Artist",
                "DELETE FROM Artist",
                "INSERT INTO Artist"
        };
        for (String question : questions) {
            assertIntent(question, IntentType.SQL);
            assertThat(readOnlyGuard.rejects(question))
                    .as(question)
                    .isTrue();
        }
    }

    @Test
    void currentKeywordGaps() {
        assertIntent("哪个艺术家的专辑最多？", IntentType.CLARIFICATION);
        assertIntent("列出所有艺术家", IntentType.CLARIFICATION);
        assertIntent("指南里，游客可以查询什么信息？", IntentType.CLARIFICATION);
        assertIntent("数据库里有多少位艺术家？景区指南先别看", IntentType.CLARIFICATION);

        assertIntent("查询最高温度是什么意思？", IntentType.SQL);
        assertIntent("统计一下这篇指南写得好不好", IntentType.SQL);
        assertIntent("销量好不好", IntentType.SQL);

        assertIntent("景区指南里如何删除浏览记录？", IntentType.SQL);
        assertThat(readOnlyGuard.rejects("景区指南里如何删除浏览记录？")).isTrue();

        assertIntent("如何更新景区指南？", IntentType.SQL);
        assertThat(readOnlyGuard.rejects("如何更新景区指南？")).isFalse();

        assertIntent("修改艺术家名称", IntentType.SQL);
        assertThat(readOnlyGuard.rejects("修改艺术家名称")).isFalse();

        String rename = "请把艺术家名字改成 Queen";
        assertIntent(rename, IntentType.CLARIFICATION);
        assertThat(readOnlyGuard.rejects(rename)).isTrue();
    }

    private void assertIntent(String question, IntentType expected) {
        IntentResult result = classifier.classify(question);
        assertThat(result.intent()).as(question).isEqualTo(expected);
        assertThat(result.reason()).as(question).isNotBlank();
        assertThat(result.confidence()).as(question).isBetween(0.0, 1.0);
    }

    private void assertClarification(String question) {
        assertIntent(question, IntentType.CLARIFICATION);
    }

}
