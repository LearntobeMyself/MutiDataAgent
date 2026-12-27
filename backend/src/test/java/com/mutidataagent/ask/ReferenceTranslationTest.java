package com.mutidataagent.ask;

import com.mutidataagent.rag.query.RagQueryService;
import com.mutidataagent.rag.query.RagSource;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

class ReferenceTranslationTest {

    private static final String TERM = "He shall hold his Office during the Term of four Years.";
    private static final String CITE = "\n\n出处：us-constitution.pdf 第1页";

    @Test
    void chineseQuestionKeepsTheEnglishSentenceAndLabelsTheTranslation() {
        AtomicInteger calls = new AtomicInteger();
        String formatted = ReferenceTranslation.apply(
                "美国宪法里总统的任期是多长？",
                "总统任期是四年。",
                List.of(source(TERM, 0.82, true)),
                original -> {
                    calls.incrementAndGet();
                    return "不应再翻译";
                });

        assertThat(calls).hasValue(0);
        assertThat(formatted).isEqualTo(TERM + "\n\n参考翻译：总统任期是四年。" + CITE);
    }

    @Test
    void englishOnlyAnswerIsTranslatedOnce() {
        AtomicInteger calls = new AtomicInteger();
        String formatted = ReferenceTranslation.apply(
                "美国宪法里总统的任期是多长？",
                TERM,
                List.of(source(TERM, 0.82, true)),
                original -> {
                    calls.incrementAndGet();
                    return "他的任期为四年。";
                });

        assertThat(calls).hasValue(1);
        assertThat(formatted).isEqualTo(TERM + "\n\n参考翻译：他的任期为四年。" + CITE);
    }

    @Test
    void existingTranslationIsNormalizedWithoutAnotherCall() {
        AtomicInteger calls = new AtomicInteger();
        String formatted = ReferenceTranslation.apply(
                "总统任期是多长？",
                TERM + "\n参考翻译：他的任期为四年。",
                List.of(source(TERM, 0.9, true)),
                original -> {
                    calls.incrementAndGet();
                    return "不应再翻译";
                });

        assertThat(calls).hasValue(0);
        assertThat(formatted).isEqualTo(TERM + "\n\n参考翻译：他的任期为四年。" + CITE);
    }

    @Test
    void englishQuestionDropsReferenceTranslation() {
        String formatted = ReferenceTranslation.apply(
                "What is the presidential term?",
                TERM + "\n\n参考翻译：他的任期为四年。",
                List.of(source(TERM, 0.9, true)),
                original -> "不应出现");

        assertThat(formatted).isEqualTo(TERM + CITE);
        assertThat(formatted).doesNotContain("参考翻译");
    }

    @Test
    void englishVersionQuestionDropsAnUnaskedRangeAside() {
        String formatted = ReferenceTranslation.apply(
                "What Bluetooth version does this portable speaker use?",
                "The user manual lists the Bluetooth version as V5.0 (with a wireless range of up to 10 m).",
                List.of(source("Bluetooth version: V5.0. Wireless range: Up to 10 m.", 0.8, true)),
                original -> "不应出现");

        assertThat(formatted).contains("V5.0");
        assertThat(formatted).doesNotContain("10 m");
        assertThat(formatted).doesNotContain("参考翻译");
    }

    @Test
    void chineseEvidenceStaysAsWritten() {
        String answer = "三人行，必有我师焉。";
        String formatted = ReferenceTranslation.apply(
                "三人行怎么说？",
                answer,
                List.of(source(answer, 0.88, true)),
                original -> "不应翻译");

        assertThat(formatted).isEqualTo(answer);
    }

    @Test
    void refusalAndExclusiveAnswersStayUntouched() {
        assertThat(ReferenceTranslation.apply(
                "总统任期是多长？",
                RagQueryService.INSUFFICIENT_ANSWER,
                List.of(source(TERM, 0.9, true)),
                original -> "不应翻译")).isEqualTo(RagQueryService.INSUFFICIENT_ANSWER);
        String exclusive = "资料里只写了这些，没有写出其他的：Bluetooth version: V5.0";
        assertThat(ReferenceTranslation.apply(
                "蓝牙还有什么版本",
                exclusive,
                List.of(source("Bluetooth version: V5.0", 0.9, true)),
                original -> "不应翻译")).isEqualTo(exclusive);
    }

    @Test
    void databaseNumberStaysAboveTheDocumentSentence() {
        String formatted = ReferenceTranslation.apply(
                "专辑最多的艺术家是谁？文档里怎么形容？",
                "数据库里有 21 张专辑。演奏特点是双吉他。",
                List.of(source("The band is known for twin guitars and epic melody.", 0.8, true)),
                original -> "不应再翻译");

        assertThat(formatted).startsWith("数据库里有 21 张专辑。");
        assertThat(formatted).contains("The band is known for twin guitars and epic melody.");
        assertThat(formatted).contains("参考翻译：演奏特点是双吉他。");
    }

    @Test
    void belowThresholdEnglishIsNotPromoted() {
        String answer = "总统任期是四年。";
        assertThat(ReferenceTranslation.apply(
                "总统任期是多长？",
                answer,
                List.of(source(TERM, 0.2, false)),
                original -> "不应翻译")).isEqualTo(answer);
    }

    @Test
    void quotedFragmentInsideChineseBecomesOriginalPlusTranslation() {
        String sourceText = "He shall hold his Office during the Term of four Years, and, together with the Vice President chosen for the same Term, be elected, as follows: Each State shall appoint electors.";
        String answer = "根据美国宪法第二条第一款，总统的任期是四年（\"He shall hold his Office during the Term of four Years\"），副总统的任期相同。";
        String formatted = ReferenceTranslation.apply(
                "美国宪法里总统的任期是多长？",
                answer,
                List.of(source(sourceText, 0.86, true)),
                original -> "不应再翻译");

        assertThat(formatted).startsWith("He shall hold his Office during the Term of four Years");
        assertThat(formatted).contains("参考翻译：");
        assertThat(formatted.substring(formatted.indexOf("参考翻译："))).doesNotContain("He shall");
        assertThat(formatted).contains("总统的任期是四年");
        assertThat(formatted).doesNotContain("Each State");
    }

    @Test
    void versionAndRangeQuestionQuotesThoseLinesInsteadOfTheManualHeader() {
        String manual = """
                page_idx 0 Portable BT Speaker User Manual Notice: Please read user manual carefully.
                Bluetooth version: V5.0
                Wireless range: Up to 10 m
                """;
        String formatted = ReferenceTranslation.apply(
                "便携蓝牙音箱的蓝牙版本和无线距离是多少？",
                "page_idx 0 Portable BT Speaker User Manual Notice: Please read user manual carefully.\n\n参考翻译：蓝牙版本 V5.0，无线距离 10 米。另外它有可充电电池。",
                List.of(source(manual, 0.5, true)),
                original -> "不应再翻译");

        assertThat(formatted).contains("Bluetooth version: V5.0");
        assertThat(formatted).contains("Wireless range: Up to 10 m");
        assertThat(formatted).doesNotContain("page_idx");
        assertThat(formatted).contains("参考翻译：");
        assertThat(formatted.substring(formatted.indexOf("参考翻译："))).doesNotContain("电池");
    }

    @Test
    void quotedSourceIsRecognized() {
        assertThat(ReferenceTranslation.quotesRetrievedText(
                TERM + "\n\n参考翻译：他的任期为四年。",
                List.of(source(TERM, 0.9, true)))).isTrue();
        assertThat(ReferenceTranslation.quotesRetrievedText(
                "总统任期是四年。",
                List.of(source(TERM, 0.9, true)))).isFalse();
        assertThat(ReferenceTranslation.quotesRetrievedText(
                "The user manual lists the Bluetooth version as V5.0.",
                List.of(source(
                        "Specification: - Bluetooth version: V5.0 -Wireless range: Up to 10 m",
                        0.5,
                        true)))).isTrue();
    }

    @Test
    void versionQuestionQuotesOnlyThatAttributeAndCitesThePage() {
        String manual = "page_idx 0 Portable BT Speaker User Manual Notice. "
                + "Specification: - Bluetooth version: V5.0 -Wireless range: Up to 10 m "
                + "- Rechargeable battery: ${ }^{\\prime} 3.";
        RagSource source = new RagSource(
                "c1",
                "d1",
                "ohr-bench-demo-manual-DUDE_190275684ba8b70e559983757bad6e4c.pdf",
                1,
                "",
                0.5,
                manual,
                Map.of(),
                true);
        String formatted = ReferenceTranslation.apply(
                "这台便携音箱用的蓝牙是什么版本？请给出文档名和页码。",
                "文档名：`_190275684`。无线范围最远 10 米。“ ”。",
                List.of(source),
                original -> "蓝牙版本是 V5.0。");

        assertThat(formatted).contains("Bluetooth version: V5.0");
        assertThat(formatted).doesNotContain("Rechargeable");
        assertThat(formatted).doesNotContain("Up to 10 m");
        assertThat(formatted).doesNotContain("page_idx");
        assertThat(formatted).contains("参考翻译：蓝牙版本是 V5.0。");
        assertThat(formatted.substring(formatted.indexOf("参考翻译："))).doesNotContain("10 米");
        assertThat(formatted).contains("出处：ohr-bench-demo-manual-DUDE_190275684ba8b70e559983757bad6e4c.pdf 第1页");
        assertThat(formatted.substring(0, formatted.indexOf("出处："))).doesNotContain("_190275684");
    }

    @Test
    void libertyCueUsesThatSentenceInsteadOfAnotherPageOneLine() {
        String liberty = "secure the Blessings of Liberty to ourselves and our Posterity";
        String other = "Virginia ten, North Carolina five, South Carolina five, and Georgia three.";
        String formatted = ReferenceTranslation.apply(
                "美国宪法原文里还有哪些关于自由的表述？",
                "根据已入库的文档，无法回答这个问题。",
                List.of(
                        source(other, 0.9, true),
                        source(liberty, 0.7, true)),
                original -> "不应再翻译");

        assertThat(formatted).contains("Blessings of Liberty");
        assertThat(formatted).doesNotContain("Virginia ten");
    }

    @Test
    void denialWithoutACueDoesNotAttachAnotherPassage() {
        String formatted = ReferenceTranslation.apply(
                "美国宪法原文里还有哪些关于自由的表述？",
                "根据已入库的文档，无法回答这个问题。",
                List.of(source("Virginia ten, North Carolina five, South Carolina five, and Georgia three.", 0.9, true)),
                original -> "不应再翻译");

        assertThat(formatted).doesNotContain("Virginia ten");
        assertThat(formatted).contains("无法回答");
    }

    private static RagSource source(String content, double similarity, boolean above) {
        return new RagSource("c1", "d1", "us-constitution.pdf", 1, "", similarity, content, Map.of(), above);
    }
}
