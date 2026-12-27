package com.mutidataagent.ask;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

class SessionInvoiceCountTest {

    private static final String QUESTION =
            "结合Richard Cunningham2024年的发票张数，以及手册里 Portable BT Speaker 的蓝牙版本，分别回答。发票张数按 Invoice 表计数。";

    @Test
    void combinedAnswerKeepsTheCountAlreadyExecutedForThatYear() {
        String answer = SessionInvoiceCount.bind(
                QUESTION,
                history(),
                "2024 年 3 张。手册里的蓝牙版本是 V5.0。");
        assertThat(answer).contains("2024 年 2 张");
        assertThat(answer).doesNotContain("3 张");
        assertThat(answer).contains("V5.0");
    }

    @Test
    void recountThatDroppedTheCustomerStillUsesTheEarlierCount() {
        String answer = SessionInvoiceCount.bind(
                QUESTION,
                history(),
                "2024 年的发票共 **83 张**。Bluetooth version: V5.0。");
        assertThat(answer).contains("2 张");
        assertThat(answer).doesNotContain("83");
        assertThat(answer).contains("V5.0");
    }

    @Test
    void documentOnlyAnswerStillStatesTheStoredCount() {
        String answer = SessionInvoiceCount.bind(
                QUESTION,
                history(),
                "手册里的蓝牙版本是 V5.0。");
        assertThat(answer).contains("2024年发票张数为 2 张");
        assertThat(answer).contains("V5.0");
    }

    @Test
    void matchingCountStaysUntouched() {
        String original = "2024 年 2 张。蓝牙版本 V5.0。";
        assertThat(SessionInvoiceCount.bind(QUESTION, history(), original)).isEqualTo(original);
    }

    @Test
    void explanationDropsAnEarlierInvoiceCount() {
        String answer = SessionInvoiceCount.omitStaleMeasures(
                "Richard Cunningham 在 2024 年有 2 张发票。他全部发票一共 7 张。",
                history(),
                Set.of("2"));
        assertThat(answer).contains("2 张");
        assertThat(answer).doesNotContain("7");
    }

    @Test
    void aFreshCountQuestionIsNotRewritten() {
        String original = "2024 年 3 张。";
        assertThat(SessionInvoiceCount.bind(
                "Richard Cunningham在2024年有多少张发票？",
                history(),
                original)).isEqualTo(original);
    }

    private static List<ConversationTurn> history() {
        return List.of(
                new ConversationTurn(
                        "一共多少张",
                        "Richard Cunningham这个客户一共有多少张发票？",
                        Map.of(),
                        "InvoiceCount=7",
                        null,
                        "Richard Cunningham",
                        "person"),
                new ConversationTurn(
                        "只统计2024年",
                        "只统计2024年，Richard Cunningham这个客户有多少张发票？",
                        Map.of(),
                        "InvoiceCount=2",
                        null,
                        null,
                        null));
    }
}
