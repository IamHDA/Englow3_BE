package com.englow3.roadmap.service.impl;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.Test;

import com.englow3.exam.api.ScoredExamAttemptReader;
import com.englow3.exam.api.ScoredExamAttemptReader.SectionScore;
import com.englow3.exam.api.ScoredExamAttemptReader.Sitting;
import com.englow3.roadmap.entity.CefrLevel;
import com.englow3.roadmap.query.LevelBandQuery;
import com.englow3.roadmap.service.RoadmapProgression;
import com.englow3.user.api.PlacementRecorder;

class LevelCheckRecorderImplTest {

    private static final Instant NOW = Instant.parse("2026-12-02T03:00:00Z");
    private static final Instant STARTED = NOW.minusSeconds(900);

    private final ScoredExamAttemptReader sittings = mock(ScoredExamAttemptReader.class);
    private final LevelBandQuery bands = mock(LevelBandQuery.class);
    private final PlacementRecorder placementRecorder = mock(PlacementRecorder.class);
    private final RoadmapProgression progression = mock(RoadmapProgression.class);
    private final LevelCheckRecorderImpl recorder = new LevelCheckRecorderImpl(sittings, bands, placementRecorder,
            progression, Clock.fixed(NOW, ZoneOffset.UTC));

    private final UUID learner = UUID.randomUUID();
    private final UUID attempt = UUID.randomUUID();

    private static SectionScore section(String type, String awarded, String status) {
        return new SectionScore(type, awarded == null ? null : new BigDecimal(awarded), new BigDecimal("10"), status);
    }

    private Sitting sitting(String examType, boolean scored, boolean full, List<SectionScore> sections) {
        return new Sitting(attempt, UUID.randomUUID(), examType, null, null, scored, full, null, null,
                scored ? NOW : null, sections, STARTED, scored ? "SCORED" : "AWAITING_GRADES");
    }

    /** Reading 100% is C2 and listening 50% is B1: (6*40 + 3*30) / 70 = 4.7 -> B2 without speaking. */
    private void conversions() {
        when(bands.asOf(any())).thenReturn((section, percent) -> section.equals("READING") ? CefrLevel.C2
                : section.equals("LISTENING") ? CefrLevel.B1 : CefrLevel.A1);
    }

    private List<SectionScore> writtenAndSkippedSpeaking() {
        return List.of(section("READING", "10", "SUBMITTED"), section("LISTENING", "5", "SUBMITTED"),
                section("SPEAKING", null, "SKIPPED"));
    }

    @Test
    void aScoredLevelCheckIsRecordedOnTheProfileKeyedByItsAttemptAndOnTheMilestone() {
        conversions();
        when(sittings.read(attempt, learner))
                .thenReturn(Optional.of(sitting("LEVEL_CHECK", true, true, writtenAndSkippedSpeaking())));

        recorder.record(learner, attempt);

        verify(placementRecorder).recordLevelCheck(learner, attempt, "B2", STARTED);
        verify(progression).recordLevelCheck(learner, attempt, STARTED, CefrLevel.B2);
    }

    @Test
    void speakingCountsWhenItWasSat() {
        conversions();
        // A1 speaking: (6*40 + 3*30 + 1*30) / 100 = 3.6 -> B1
        when(sittings.read(attempt, learner)).thenReturn(
                Optional.of(sitting("LEVEL_CHECK", true, true, List.of(section("READING", "10", "SUBMITTED"),
                        section("LISTENING", "5", "SUBMITTED"), section("SPEAKING", "1", "SUBMITTED")))));

        recorder.record(learner, attempt);

        verify(placementRecorder).recordLevelCheck(learner, attempt, "B1", STARTED);
    }

    /**
     * Recording again - a redelivered announcement, the sweep - hands the same attempt over; each side takes it once.
     */
    @Test
    void recordingTheSameAttemptAgainOffersItAgainToTheGuardsThatTakeItOnce() {
        conversions();
        when(sittings.read(attempt, learner))
                .thenReturn(Optional.of(sitting("LEVEL_CHECK", true, true, writtenAndSkippedSpeaking())));

        recorder.record(learner, attempt);
        recorder.record(learner, attempt);

        verify(placementRecorder, org.mockito.Mockito.times(2)).recordLevelCheck(learner, attempt, "B2", STARTED);
        verify(progression, org.mockito.Mockito.times(2)).recordLevelCheck(learner, attempt, STARTED, CefrLevel.B2);
    }

    @Test
    void anotherKindOfPaperIsNotALevelCheck() {
        when(sittings.read(attempt, learner))
                .thenReturn(Optional.of(sitting("MOCK", true, true, writtenAndSkippedSpeaking())));

        recorder.record(learner, attempt);

        verifyNoInteractions(placementRecorder, progression);
    }

    @Test
    void aSittingNotScoredYetOrAPracticeOrSomeoneElsesIsIgnored() {
        when(sittings.read(attempt, learner)).thenReturn(
                Optional.of(sitting("LEVEL_CHECK", false, true, writtenAndSkippedSpeaking())),
                Optional.of(sitting("LEVEL_CHECK", true, false, writtenAndSkippedSpeaking())), Optional.empty());

        recorder.record(learner, attempt);
        recorder.record(learner, attempt);
        recorder.record(learner, attempt);

        verifyNoInteractions(placementRecorder, progression);
    }

    @Test
    void aScoredSittingWithoutBothWrittenSectionsMarkedRecordsNothing() {
        conversions();
        when(sittings.read(attempt, learner)).thenReturn(
                Optional.of(sitting("LEVEL_CHECK", true, true, List.of(section("READING", "10", "SUBMITTED")))));

        recorder.record(learner, attempt);

        verify(placementRecorder, never()).recordLevelCheck(any(), any(), any(), any());
        verify(progression, never()).recordLevelCheck(any(), any(), any(), any());
    }
}
