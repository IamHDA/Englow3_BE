package com.englow3.roadmap.helper;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.util.List;
import java.util.function.BiFunction;

import org.junit.jupiter.api.Test;

import com.englow3.exam.api.ScoredExamAttemptReader.SectionScore;
import com.englow3.roadmap.entity.CefrLevel;

class LevelCheckReadingTest {

    /**
     * Stands for the certificate-less score_conversions rows: reading 60 is B2, listening 60 is B1, speaking 61 and
     * over is B2.
     */
    private final BiFunction<String, BigDecimal, CefrLevel> bandOf = (section, percent) -> {
        int cut = percent.intValue();
        return switch (section) {
            case "READING" -> cut >= 90 ? CefrLevel.C2 : cut >= 60 ? CefrLevel.B2 : CefrLevel.A1;
            case "LISTENING" -> cut >= 90 ? CefrLevel.C2 : cut >= 45 ? CefrLevel.B1 : CefrLevel.A1;
            case "SPEAKING" -> cut >= 77 ? CefrLevel.C1 : cut >= 61 ? CefrLevel.B2 : CefrLevel.A1;
            default -> throw new IllegalArgumentException(section);
        };
    };

    private static SectionScore section(String type, String awarded, String max, String status) {
        return new SectionScore(type, awarded == null ? null : new BigDecimal(awarded), new BigDecimal(max), status);
    }

    @Test
    void readsEachSectionFromItsOwnConversionAndCombinesThemOnceScored() {
        var reading = LevelCheckReading.of(List.of(section("READING", "6", "10", "SUBMITTED"),
                section("LISTENING", "5", "10", "SUBMITTED"), section("SPEAKING", "6", "9", "SUBMITTED")), true,
                bandOf);

        assertThat(reading.vocabularyLevel()).isEqualTo(CefrLevel.B2);
        assertThat(reading.listeningLevel()).isEqualTo(CefrLevel.B1);
        assertThat(reading.speakingLevel()).isEqualTo(CefrLevel.B2);
        // 4*40 + 3*30 + 4*30 = 370 -> B1
        assertThat(reading.resultLevel()).isEqualTo(CefrLevel.B1);
        assertThat(reading.provisionalLevel()).isNull();
        assertThat(reading.speakingSkipped()).isFalse();
    }

    @Test
    void aSkippedSpeakingSectionLeavesTheWrittenPartsToMakeTheWhole() {
        var reading = LevelCheckReading.of(List.of(section("READING", "6", "10", "SUBMITTED"),
                section("LISTENING", "5", "10", "SUBMITTED"), section("SPEAKING", null, "9", "SKIPPED")), true, bandOf);

        assertThat(reading.speakingSkipped()).isTrue();
        assertThat(reading.speakingLevel()).isNull();
        // (4*40 + 3*30) / 70 = 3.57 -> B1
        assertThat(reading.resultLevel()).isEqualTo(CefrLevel.B1);
    }

    @Test
    void whileSpeakingAwaitsMarksThereIsAProvisionalLevelFromTheWrittenPartsAndNoFinalOne() {
        var reading = LevelCheckReading.of(List.of(section("READING", "9", "10", "SUBMITTED"),
                section("LISTENING", "9", "10", "SUBMITTED"), section("SPEAKING", null, "9", "SUBMITTED")), false,
                bandOf);

        assertThat(reading.vocabularyLevel()).isEqualTo(CefrLevel.C2);
        assertThat(reading.speakingLevel()).isNull();
        assertThat(reading.speakingSkipped()).isFalse();
        assertThat(reading.provisionalLevel()).isEqualTo(CefrLevel.C2);
        assertThat(reading.resultLevel()).isNull();
    }

    @Test
    void nothingIsReadFromASectionWithoutMarks() {
        var reading = LevelCheckReading.of(List.of(section("READING", "6", "10", "SUBMITTED"),
                section("LISTENING", null, "10", "IN_PROGRESS"), section("SPEAKING", null, "9", "NOT_STARTED")), false,
                bandOf);

        assertThat(reading.vocabularyLevel()).isEqualTo(CefrLevel.B2);
        assertThat(reading.listeningLevel()).isNull();
        assertThat(reading.provisionalLevel()).isNull();
        assertThat(reading.resultLevel()).isNull();
    }

    @Test
    void aScoredPaperWithoutASpeakingSectionIsJudgedOnItsWrittenParts() {
        var reading = LevelCheckReading.of(
                List.of(section("READING", "6", "10", "SUBMITTED"), section("LISTENING", "5", "10", "SUBMITTED")), true,
                bandOf);

        assertThat(reading.speakingSkipped()).isFalse();
        assertThat(reading.resultLevel()).isEqualTo(CefrLevel.B1);
    }

    @Test
    void aSectionWorthNothingHasNoBand() {
        var reading = LevelCheckReading.of(List.of(section("READING", "0", "0", "SUBMITTED")), true, bandOf);

        assertThat(reading.vocabularyLevel()).isNull();
        assertThat(reading.resultLevel()).isNull();
    }

    @Test
    void thePercentageIsRoundedDownToTwoPlaces() {
        // 2/3 is 66.66, not 66.67; the converter sees what the learner earned and never a hair more.
        BigDecimal[] seen = new BigDecimal[1];
        LevelCheckReading.of(List.of(section("READING", "2", "3", "SUBMITTED")), false, (type, percent) -> {
            seen[0] = percent;
            return CefrLevel.B1;
        });

        assertThat(seen[0]).isEqualByComparingTo("66.66");
    }
}
