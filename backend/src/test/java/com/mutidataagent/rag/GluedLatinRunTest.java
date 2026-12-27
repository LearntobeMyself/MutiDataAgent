package com.mutidataagent.rag;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class GluedLatinRunTest {

    @Test
    void detectsAPositionedLineThatLostEverySpace() {
        assertThat(GluedLatinRun.contains("Fourscoreandsevenyearsago")).isTrue();
    }

    @Test
    void leavesASpacedSentenceAndANormalLongWord() {
        assertThat(GluedLatinRun.contains("Four score and seven years ago")).isFalse();
        assertThat(GluedLatinRun.contains("representatives")).isFalse();
        assertThat(GluedLatinRun.contains(null)).isFalse();
    }
}
