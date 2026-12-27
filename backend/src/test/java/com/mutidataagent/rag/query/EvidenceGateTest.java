package com.mutidataagent.rag.query;

import com.mutidataagent.rag.store.RetrievedChunk;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class EvidenceGateTest {

    @Test
    void speakerBluetoothFactIsSupported() {
        assertThat(EvidenceGate.supports(
                "What Bluetooth version does this portable speaker use?",
                List.of(chunk("Portable BT Speaker. Bluetooth version: V5.0")))).isTrue();
    }

    @Test
    void speakerWarrantyIsNotInTheSameChunk() {
        assertThat(EvidenceGate.supports(
                "What is the warranty period of the Portable BT Speaker?",
                List.of(chunk("Portable BT Speaker. Bluetooth version: V5.0")))).isFalse();
    }

    @Test
    void chineseAttributeMustAppear() {
        assertThat(EvidenceGate.supports(
                "二楼西侧接待室的访客登记册编号是什么？",
                List.of(chunk("二楼西侧接待室访客登记册编号 KB01-VISITOR-7301")))).isTrue();
        assertThat(EvidenceGate.supports(
                "二楼西侧接待室的全年保险额度是多少？",
                List.of(chunk("二楼西侧接待室访客登记册编号 KB01-VISITOR-7301")))).isFalse();
    }

    @Test
    void whoOfRequiresTheRoleWord() {
        assertThat(EvidenceGate.supports(
                "Who is the CEO of the visitor guide publisher?",
                List.of(chunk("Scenic guide page one. Visitors can query attraction information.")))).isFalse();
    }

    @Test
    void curlyApostropheStillCountsAsLlmRefusal() {
        assertThat(EvidenceGate.looksLikeLlmRefusal(
                "I don’t know based on the provided materials.")).isTrue();
    }

    @Test
    void chineseQuestionAgainstEnglishEvidenceIsUncertain() {
        assertThat(EvidenceGate.decide(
                "北门备用钥匙的密码是什么？",
                List.of(chunk("The north gate spare key code is KB03-GATE-4418."))))
                .isEqualTo(EvidenceGate.Decision.UNCERTAIN);
    }

    @Test
    void englishQuestionAgainstChineseEvidenceIsUncertain() {
        assertThat(EvidenceGate.decide(
                "What is the visitor register number?",
                List.of(chunk("二楼西侧接待室访客登记册编号 KB01-VISITOR-7301"))))
                .isEqualTo(EvidenceGate.Decision.UNCERTAIN);
    }

    @Test
    void sameLanguageParaphraseIsUncertainWhenTheTopicIsPresent() {
        assertThat(EvidenceGate.decide(
                "二楼西侧接待室的来宾签到本号码是什么？",
                List.of(chunk("二楼西侧接待室访客登记册编号 KB01-VISITOR-7301"))))
                .isEqualTo(EvidenceGate.Decision.UNCERTAIN);
    }

    @Test
    void poemLineIsUncertainWhenTheQuestionOnlySharesOneCharacter() {
        assertThat(EvidenceGate.decide(
                "春晓里哪一句写到了鸟？",
                List.of(chunk("春眠不觉晓，处处闻啼鸟。夜来风雨声，花落知多少。"))))
                .isEqualTo(EvidenceGate.Decision.UNCERTAIN);
    }

    @Test
    void shortEnglishContentWordKeepsTheChunkInSemanticCheck() {
        // Answer phrases are no longer injected into retrieval, so a look-like
        // question needs semantic verification even when the chunk contains it.
        assertThat(EvidenceGate.decide(
                "What did the old man's eye look like?",
                List.of(chunk("He thought it was the eye of a vulture."))))
                .isEqualTo(EvidenceGate.Decision.UNCERTAIN);
        assertThat(EvidenceGate.decide(
                "What did the old man's eye look like?",
                List.of(chunk("The old man sat quietly near the window."))))
                .isEqualTo(EvidenceGate.Decision.UNCERTAIN);
    }

    @Test
    void sharedUnitOrWorkTitleDoesNotAnswerARequestedDetail() {
        assertThat(EvidenceGate.decide(
                "How many nights did the narrator watch the old man?",
                List.of(chunk("A neighbour heard a shriek during the night."))))
                .isEqualTo(EvidenceGate.Decision.UNCERTAIN);
        assertThat(EvidenceGate.decide(
                "How does the Gettysburg Address describe government in its closing words?",
                List.of(chunk("THE GETTYSBURG ADDRESS OF Abraham Lincoln NOVEMBER 19, 1863"))))
                .isEqualTo(EvidenceGate.Decision.UNCERTAIN);
    }

    @Test
    void explicitHedgeCountsAsRefusal() {
        assertThat(EvidenceGate.looksLikeLlmRefusal("无法明确得知卖了什么。")).isTrue();
    }

    @Test
    void distinctivePhraseInTheChunkPassesWithoutASemanticCall() {
        assertThat(EvidenceGate.decide(
                "甲乙丙丁在文中指什么？",
                List.of(chunk("甲乙丙丁，是库房的暗语。"))))
                .isEqualTo(EvidenceGate.Decision.PASS);
        assertThat(EvidenceGate.lexicalQuote(
                "甲乙丙丁在文中指什么？",
                List.of(chunk("甲乙丙丁，是库房的暗语。"))))
                .contains("甲乙丙丁");
        assertThat(EvidenceGate.decide(
                "戊己庚出现在哪一句？",
                List.of(chunk("原文写着戊己庚，后面是别的话。"))))
                .isEqualTo(EvidenceGate.Decision.PASS);
        assertThat(EvidenceGate.decide(
                "Where is lumenix mentioned?",
                List.of(chunk("The lumenix lamp stays on for seven nights."))))
                .isEqualTo(EvidenceGate.Decision.PASS);
    }

    @Test
    void twoDistinctiveWordsAlreadyInTheChunkPassAcrossScripts() {
        assertThat(EvidenceGate.decide(
                "请根据已入库的英国史导读说明 British Crown 在原文里的意思",
                List.of(chunk("The British Crown is mentioned in the charter."))))
                .isEqualTo(EvidenceGate.Decision.PASS);
        assertThat(EvidenceGate.lexicalQuote(
                "请根据已入库的英国史导读说明 British Crown 在原文里的意思",
                List.of(chunk("The British Crown is mentioned in the charter."))))
                .contains("British Crown");
    }

    @Test
    void wordingQuestionPassesWhenThePhraseIsAlreadyInTheChunk() {
        assertThat(EvidenceGate.decide(
                "甲乙丙丁的含义是什么？",
                List.of(chunk("甲乙丙丁，是库房的暗语。"))))
                .isEqualTo(EvidenceGate.Decision.PASS);
        assertThat(EvidenceGate.decide(
                "二楼西侧接待室的全年保险额度是多少？",
                List.of(chunk("二楼西侧接待室访客登记册编号 KB01-VISITOR-7301"))))
                .isEqualTo(EvidenceGate.Decision.UNCERTAIN);
        assertThat(EvidenceGate.decide(
                "甲乙丙丁的原句是什么？",
                List.of(chunk("甲乙丙丁，是库房的暗语。"))))
                .isEqualTo(EvidenceGate.Decision.PASS);
    }

    @Test
    void classicLineAlreadyInTheChunkPassesWithoutSemantics() {
        assertThat(EvidenceGate.decide(
                "三人行怎么说？",
                List.of(chunk("三人行，必有我师焉。"))))
                .isEqualTo(EvidenceGate.Decision.PASS);
        assertThat(EvidenceGate.decide(
                "己所不欲的下一句是什么？",
                List.of(chunk("己所不欲，勿施于人。"))))
                .isEqualTo(EvidenceGate.Decision.PASS);
    }

    @Test
    void unrelatedSameLanguageQuestionIsLeftForSemanticVerification() {
        assertThat(EvidenceGate.decide(
                "仓库货架的承重是多少？",
                List.of(chunk("游客可以查询景点信息。"))))
                .isEqualTo(EvidenceGate.Decision.UNCERTAIN);
    }

    @Test
    void overlapStillSupportsAQuestionWithoutOf() {
        assertThat(EvidenceGate.supports(
                "游客可以查询什么信息？",
                List.of(chunk("游客可以查询景点信息。")))).isTrue();
    }


    @Test
    void gettysburgClosingQuoteStaysUncertainWithoutInjectedHints() {
        assertThat(EvidenceGate.decide(
                "葛底斯堡演说结尾说什么样的政府不会从地球上消失？",
                List.of(chunk("that government of the people by the people for the people, shall not perish from the earth."))))
                .isEqualTo(EvidenceGate.Decision.UNCERTAIN);
    }

    private static RetrievedChunk chunk(String content) {
        return new RetrievedChunk("c", "d", "doc.pdf", 1, null, content, 0.7, Map.of());
    }
}
