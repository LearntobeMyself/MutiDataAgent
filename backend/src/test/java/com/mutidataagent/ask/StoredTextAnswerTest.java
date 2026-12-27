package com.mutidataagent.ask;

import com.mutidataagent.rag.query.RagSource;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class StoredTextAnswerTest {

    @Test
    void cutScanIsShownInStoredPiecesWithoutTheMissingWordFilledIn() {
        String answer = StoredTextAnswer.apply(
                "葛底斯堡演说里民有、民治、民享的英文怎么说？",
                "government of the people, by the people, for the people",
                List.of(
                        source("government of the people, by the people, for the p"),
                        source("It is rather for us to be here dedicated to the unfinished work."),
                        source("eople, shall not perish from the earth.")));
        assertThat(answer).contains("没有补写");
        assertThat(answer).contains("for the p");
        assertThat(answer).contains("eople, shall not perish from the earth.");
        assertThat(answer).doesNotContain("unfinished work");
        assertThat(answer).doesNotContain("for the people");
    }

    @Test
    void sentenceMissingFromTheLibraryIsNotWrittenIn() {
        String answer = StoredTextAnswer.apply(
                "《麦琪的礼物》里德拉的祈祷原话是什么？",
                "Please God, make him think I am still pretty.",
                List.of(source("Twenty-one dollars they took from her for it.")));
        assertThat(answer).startsWith("已入库的文档里没有这句原话");
        assertThat(answer).contains("相邻原文");
        assertThat(answer).contains("Twenty-one dollars");
        assertThat(answer).doesNotContain("Please God");
        assertThat(answer).doesNotContain("still pretty");
    }

    @Test
    void storedPrayerIsQuotedInsteadOfReportedMissing() {
        String answer = StoredTextAnswer.apply(
                "吉姆回家前，德拉低声祈祷的原话是什么？",
                "已入库的文档里没有这句原话。",
                List.of(source("now she whispered: “Please God, make him think I am still pretty.")));
        assertThat(answer).contains("Please God, make him think I am still pretty.");
        assertThat(answer).contains("没有补写");
        assertThat(answer).doesNotContain("没有这句原话");
    }

    @Test
    void speakerWarrantyIsNotFilledFromAnotherManual() {
        String answer = StoredTextAnswer.apply(
                "音箱手册里的保修期是多久？",
                "保修期是18个月。",
                List.of(source("Portable BT Speaker User Manual\nCharge time: 3-4 hours")));
        assertThat(answer).contains("没有写保修期");
        assertThat(answer).doesNotContain("18个月");
    }

    @Test
    void speakerColorIsNotInvented() {
        String answer = StoredTextAnswer.apply(
                "便携音箱的说明书里写了机身颜色没有？",
                "机身是黑色的。",
                List.of(source("Portable BT Speaker User Manual\nBluetooth version: V5.0")));
        assertThat(answer).contains("没有写机身颜色");
        assertThat(answer).doesNotContain("黑色");
    }

    @Test
    void manualRefusalQuotesTheStoredLinesAndDropsInventedOnes() {
        String answer = StoredTextAnswer.apply(
                "根据已经入库的说明书回答：音箱手册。它支持哪些播放方式？。不要查数据库。",
                "证据不足。Line in，充电 2-4 hours。",
                List.of(source("""
                        Portable BT Speaker User Manual
                        Bluetooth V5.0
                        Function: BT/TF/FM/USB/AUX/Handsfree
                        U disk playback
                        TF card playback
                        Aux-in slot
                        Charge time: 3-4 hours
                        """)));
        assertThat(answer).contains("没有补充资料里没有的说法");
        assertThat(answer).contains("Function: BT/TF/FM/USB/AUX/Handsfree");
        assertThat(answer).contains("U disk playback");
        assertThat(answer).doesNotContain("Line in");
        assertThat(answer).doesNotContain("2-4");
        assertThat(answer).doesNotContain("Play/Pause");
    }

    @Test
    void productNameIsTheStoredTitleWhenTheAnswerDeniesIt() {
        String answer = StoredTextAnswer.apply(
                "音箱手册里的产品名称是什么？",
                "手册中没有明确写出产品名称。",
                List.of(source("Portable BT Speaker User Manual\nBluetooth V5.0")));
        assertThat(answer).contains("Portable BT Speaker User Manual");
        assertThat(answer).doesNotContain("没有明确写出");
    }

    @Test
    void gettysburgEqualLineIsNotLabeledAsTheDeclaration() {
        String answer = StoredTextAnswer.apply(
                "葛底斯堡演说与《独立宣言》分别给出一处关于人民或人的原文短语。",
                "for the people",
                List.of(
                        source("gettysburg-address-scan.pdf", "government of the people, by the people, for the p"),
                        source("gettysburg-address-scan.pdf", "eople, shall not perish from the earth."),
                        source("gettysburg-address-scan.pdf", "dedicated to the proposition that al! men are created equal.")));
        assertThat(answer).contains("for the p");
        assertThat(answer).contains("没有《独立宣言》的对应原句");
        assertThat(answer).doesNotContain("已入库的独立宣言原文");
    }

    private static RagSource source(String content) {
        return source("doc", content);
    }

    private static RagSource source(String documentName, String content) {
        return new RagSource("c", "d", documentName, 1, "", 0.9, content, Map.of(), true);
    }
}
