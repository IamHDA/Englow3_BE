package com.englow3.roadmap.helper;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

import com.englow3.roadmap.entity.CefrLevel;

/** Vocabulary 40, listening 30, speaking 30 - fixed. */
class LevelCombinerTest {

    @Test
    void roundsDownSoNobodyIsPlacedAboveWhatTheyShowed() {
        // 4*40 + 4*30 + 3*30 = 370 -> 3.7, B1 rather than B2.
        assertThat(LevelCombiner.combine(CefrLevel.B2, CefrLevel.B2, CefrLevel.B1)).isEqualTo(CefrLevel.B1);
    }

    @Test
    void speakingCountsAsMuchAsListening() {
        // 2*40 + 6*30 + 2*30 = 320 -> 3.2 and 2*40 + 2*30 + 6*30 = 320 as well.
        assertThat(LevelCombiner.combine(CefrLevel.A2, CefrLevel.C2, CefrLevel.A2))
                .isEqualTo(LevelCombiner.combine(CefrLevel.A2, CefrLevel.A2, CefrLevel.C2)).isEqualTo(CefrLevel.B1);
    }

    @Test
    void vocabularyCountsMoreThanEitherOtherPart() {
        // 4*40 + 3*30 + 3*30 = 340 -> B1, but 3*40 + 4*30 + 4*30 = 360 -> B1 too; 5*40 + 3*30 + 3*30 = 380 -> B1.
        assertThat(LevelCombiner.combine(CefrLevel.C1, CefrLevel.B1, CefrLevel.B1)).isEqualTo(CefrLevel.B1);
        // 1*40 + 6*30 + 6*30 = 400 -> B2 against 6*40 + 1*30 + 1*30 = 300 -> B1.
        assertThat(LevelCombiner.combine(CefrLevel.A1, CefrLevel.C2, CefrLevel.C2)).isEqualTo(CefrLevel.B2);
        assertThat(LevelCombiner.combine(CefrLevel.C2, CefrLevel.A1, CefrLevel.A1)).isEqualTo(CefrLevel.B1);
    }

    @Test
    void equalPartsGiveThatBand() {
        assertThat(LevelCombiner.combine(CefrLevel.C1, CefrLevel.C1, CefrLevel.C1)).isEqualTo(CefrLevel.C1);
    }

    @Test
    void withoutSpeakingTheWrittenWeightsMakeTheWhole() {
        // (4*40 + 3*30) / 70 = 3.57 -> B1. With speaking at A1 it would be 2.8 -> A2: skipping is not the same as a 0.
        assertThat(LevelCombiner.combine(CefrLevel.B2, CefrLevel.B1, null)).isEqualTo(CefrLevel.B1);
        assertThat(LevelCombiner.combine(CefrLevel.B2, CefrLevel.B1, CefrLevel.A1)).isEqualTo(CefrLevel.A2);
    }
}
