package com.mutidataagent.rag.query;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class ExclusiveVersionAnswerTest {

    @Test
    void onlyOneWrittenFactSaysNothingElse() {
        String answer = RagQueryService.whatElseAnswer(
                "蓝牙还有什么版本",
                "Bluetooth version: V5.0",
                List.of(source("Bluetooth version: V5.0 -Wireless range: Up to 10 m")));

        assertThat(answer).contains("没有写出其他的").contains("V5.0");
    }

    @Test
    void versionQuestionDoesNotDumpUnrelatedButtons() {
        String answer = RagQueryService.whatElseAnswer(
                "便携音箱的蓝牙还有什么版本",
                "V5.0",
                List.of(
                        source("1.ON/OFF 2. Mode switch to FM 3.Microphone"),
                        source("Bluetooth version: V5.0 -Wireless range: Up to 10 m")));

        assertThat(answer).contains("没有写出其他的").contains("V5.0");
        assertThat(answer).doesNotContain("ON/OFF");
    }

    @Test
    void otherAttributesUseTheSameRule() {
        String answer = RagQueryService.whatElseAnswer(
                "还有什么颜色",
                "红色",
                List.of(source("外壳颜色：红色")));

        assertThat(answer).contains("没有写出其他的").contains("红色");
    }

    @Test
    void refusalStillReportsWhatWasWritten() {
        String answer = RagQueryService.whatElseAnswer(
                "还有没有别的规格",
                "证据不足，文档没有直接回答这个问题",
                List.of(source("Output power: 10W")));

        assertThat(answer).contains("没有写出其他的").contains("10W");
    }

    @Test
    void directQuestionStaysAQuote() {
        String quote = "Bluetooth version: V5.0";
        String answer = RagQueryService.whatElseAnswer(
                "What Bluetooth version does this portable speaker use?",
                quote,
                List.of(source("Bluetooth version: V5.0")));

        assertThat(answer).isEqualTo(quote);
    }

    @Test
    void rightsQuestionIsNotReplacedByRawChunks() {
        String answer = RagQueryService.whatElseAnswer(
                "宪法里还有哪些权利",
                "Life, Liberty, and the pursuit of Happiness",
                List.of(source("Life, Liberty, and the pursuit of Happiness")));

        assertThat(answer).isEqualTo("Life, Liberty, and the pursuit of Happiness");
    }

    @Test
    void otherCustomersIsNotAWhatElseQuestion() {
        String question = "其他客户有多少位？";
        String answer = RagQueryService.whatElseAnswer(
                question,
                "查询结果是 1。",
                List.of(source("Customer")));

        assertThat(answer).isEqualTo("查询结果是 1。");
    }

    @Test
    void severalPassagesAreAllKept() {
        String answer = RagQueryService.whatElseAnswer(
                "还有哪些版本",
                "V5.0",
                List.of(
                        source("Bluetooth version: V5.0"),
                        source("Bluetooth version: V4.2")));

        assertThat(answer).contains("V5.0").contains("V4.2").contains("没有写出其他的");
    }

    private static RagSource source(String content) {
        return new RagSource("c", "d", "manual.pdf", 1, null, 0.8, content, Map.of(), true);
    }
}
