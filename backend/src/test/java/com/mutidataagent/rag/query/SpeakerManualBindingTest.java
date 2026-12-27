package com.mutidataagent.rag.query;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class SpeakerManualBindingTest {

    @Test
    void speakerWarrantyTakenFromAnotherManualIsRejected() {
        RagSource other = new RagSource(
                "c2", "d2", "heading-messy-manual.pdf", 1, "9 保修", 0.6,
                "9 保修 保修期是18个月，不含人为损坏。", Map.of(), true);
        assertThat(RagQueryService.speakerWarrantyMissing(
                "这台便携音箱的保修期是多久？",
                List.of(other))).isTrue();
    }

    @Test
    void speakerManualThatActuallyStatesWarrantyIsKept() {
        RagSource speaker = new RagSource(
                "c1", "d1", "ohr-bench-demo-manual-DUDE_190275684ba8b70e559983757bad6e4c.pdf", 2, "", 0.7,
                "Portable BT Speaker warranty is 18 months.", Map.of(), true);
        assertThat(RagQueryService.speakerWarrantyMissing(
                "这台便携音箱的保修期是多久？",
                List.of(speaker))).isFalse();
    }

    @Test
    void anotherManualCanStillAnswerItsOwnWarranty() {
        assertThat(RagQueryService.speakerWarrantyMissing(
                "保修期是几个月？",
                List.of())).isFalse();
    }
}
