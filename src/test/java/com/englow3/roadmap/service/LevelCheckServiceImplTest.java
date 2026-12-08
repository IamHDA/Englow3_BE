package com.englow3.roadmap.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.Test;

import com.englow3.exam.api.FullAttemptStarter;
import com.englow3.exam.api.ScoredExamAttemptReader;
import com.englow3.exam.api.ScoredExamAttemptReader.SectionScore;
import com.englow3.exam.api.ScoredExamAttemptReader.Sitting;
import com.englow3.roadmap.entity.CefrLevel;
import com.englow3.roadmap.query.ContentCatalogueQuery;
import com.englow3.roadmap.query.LevelBandQuery;
import com.englow3.shared.error.BadRequestException;
import com.englow3.shared.error.NotFoundException;
import com.englow3.user.api.LearnerGoalReader;
import com.englow3.user.api.UserDirectory;

class LevelCheckServiceImplTest {

    private static final Instant NOW = Instant.parse("2026-12-02T03:00:00Z");

    private final ScoredExamAttemptReader sittings = mock(ScoredExamAttemptReader.class);
    private final FullAttemptStarter starter = mock(FullAttemptStarter.class);
    private final ContentCatalogueQuery catalogue = mock(ContentCatalogueQuery.class);
    private final LevelBandQuery bands = mock(LevelBandQuery.class);
    private final LearnerGoalReader goalReader = mock(LearnerGoalReader.class);
    private final UserDirectory userDirectory = mock(UserDirectory.class);
    private final LevelCheckService service = new LevelCheckService(sittings, starter, catalogue, bands, goalReader,
            userDirectory, Clock.fixed(NOW, ZoneOffset.UTC));

    private final UUID learner = UUID.randomUUID();
    private final UUID paper = UUID.randomUUID();
    private final UUID attempt = UUID.randomUUID();

    private Sitting sitting(String status, List<SectionScore> sections) {
        boolean scored = "SCORED".equals(status);
        return new Sitting(attempt, paper, "LEVEL_CHECK", null, null, scored, true, null, null, scored ? NOW : null,
                sections, NOW.minusSeconds(600), status);
    }

    private static SectionScore section(String type, String awarded, String status) {
        return new SectionScore(type, awarded == null ? null : new BigDecimal(awarded), new BigDecimal("10"), status);
    }

    private void conversions() {
        when(bands.asOf(any()))
                .thenReturn((section, percent) -> section.equals("LISTENING") ? CefrLevel.B1 : CefrLevel.B2);
    }

    @Test
    void startsAnAttemptOfAFreshPublishedPaper() {
        UUID signedIn = learner;
        when(userDirectory.requireCurrentUserId()).thenReturn(signedIn);
        when(sittings.latestFull(learner, "LEVEL_CHECK")).thenReturn(Optional.empty());
        when(sittings.examIdsOfFullSittings(learner, "LEVEL_CHECK")).thenReturn(List.of());
        when(catalogue.levelCheckPaper(null, List.of())).thenReturn(Optional.of(paper));
        when(starter.start(paper)).thenReturn(new FullAttemptStarter.Started(attempt, paper, false));

        var started = service.start();

        assertThat(started.examAttemptId()).isEqualTo(attempt);
        assertThat(started.examId()).isEqualTo(paper);
        assertThat(started.resumed()).isFalse();
    }

    @Test
    void aRetakeIsOfferedAPaperTheLearnerHasNotSat() {
        when(userDirectory.requireCurrentUserId()).thenReturn(learner);
        when(sittings.latestFull(learner, "LEVEL_CHECK")).thenReturn(Optional.of(sitting("SCORED", List.of())));
        when(sittings.examIdsOfFullSittings(learner, "LEVEL_CHECK")).thenReturn(List.of(paper));
        UUID other = UUID.randomUUID();
        when(catalogue.levelCheckPaper(null, List.of(paper))).thenReturn(Optional.of(other));
        when(starter.start(other)).thenReturn(new FullAttemptStarter.Started(UUID.randomUUID(), other, false));

        assertThat(service.start().examId()).isEqualTo(other);
    }

    @Test
    void anOpenAttemptIsReturnedRatherThanAnotherStarted() {
        when(userDirectory.requireCurrentUserId()).thenReturn(learner);
        when(sittings.latestFull(learner, "LEVEL_CHECK")).thenReturn(Optional.of(sitting("IN_PROGRESS", List.of())));
        when(starter.start(paper)).thenReturn(new FullAttemptStarter.Started(attempt, paper, true));

        var started = service.start();

        assertThat(started.examAttemptId()).isEqualTo(attempt);
        assertThat(started.resumed()).isTrue();
        verify(catalogue, never()).levelCheckPaper(any(), any());
    }

    @Test
    void anAttemptWaitingForSpeakingMarksIsReturnedAndNoNewOneStarted() {
        when(userDirectory.requireCurrentUserId()).thenReturn(learner);
        when(sittings.latestFull(learner, "LEVEL_CHECK"))
                .thenReturn(Optional.of(sitting("AWAITING_GRADES", List.of())));

        var started = service.start();

        assertThat(started.examAttemptId()).isEqualTo(attempt);
        assertThat(started.resumed()).isTrue();
        verify(starter, never()).start(any());
    }

    @Test
    void refusesWhenNoLevelCheckPaperIsPublished() {
        when(userDirectory.requireCurrentUserId()).thenReturn(learner);
        when(sittings.latestFull(learner, "LEVEL_CHECK")).thenReturn(Optional.empty());
        when(sittings.examIdsOfFullSittings(learner, "LEVEL_CHECK")).thenReturn(List.of());
        when(catalogue.levelCheckPaper(any(), any())).thenReturn(Optional.empty());

        assertThatThrownBy(service::start).isInstanceOf(NotFoundException.class);
    }

    @Test
    void latestIsEmptyForALearnerWhoNeverStarted() {
        when(userDirectory.requireCurrentUserId()).thenReturn(learner);
        when(sittings.latestFull(learner, "LEVEL_CHECK")).thenReturn(Optional.empty());

        assertThat(service.latest()).isEmpty();
    }

    @Test
    void latestWhileSpeakingAwaitsMarksShowsTheWrittenBandsAndAProvisionalLevel() {
        conversions();
        when(userDirectory.requireCurrentUserId()).thenReturn(learner);
        when(sittings.latestFull(learner, "LEVEL_CHECK"))
                .thenReturn(Optional.of(sitting("AWAITING_GRADES", List.of(section("READING", "8", "SUBMITTED"),
                        section("LISTENING", "6", "SUBMITTED"), section("SPEAKING", null, "SUBMITTED")))));

        var view = service.latest().orElseThrow();

        assertThat(view.status()).isEqualTo("AWAITING_GRADES");
        assertThat(view.vocabLevel()).isEqualTo(CefrLevel.B2);
        assertThat(view.listeningLevel()).isEqualTo(CefrLevel.B1);
        assertThat(view.speakingLevel()).isNull();
        // (4*40 + 3*30) / 70 = 3.57 -> B1
        assertThat(view.provisionalLevel()).isEqualTo(CefrLevel.B1);
        assertThat(view.resultLevel()).isNull();
        assertThat(view.speakingSkipped()).isFalse();
        assertThat(view.scoredAt()).isNull();
    }

    @Test
    void latestOnceScoredShowsTheFinalLevelAndNoProvisionalOne() {
        conversions();
        when(userDirectory.requireCurrentUserId()).thenReturn(learner);
        when(sittings.latestFull(learner, "LEVEL_CHECK"))
                .thenReturn(Optional.of(sitting("SCORED", List.of(section("READING", "8", "SUBMITTED"),
                        section("LISTENING", "6", "SUBMITTED"), section("SPEAKING", "7", "SUBMITTED")))));

        var view = service.latest().orElseThrow();

        assertThat(view.status()).isEqualTo("SCORED");
        assertThat(view.speakingLevel()).isEqualTo(CefrLevel.B2);
        // 4*40 + 3*30 + 4*30 = 370 -> B1
        assertThat(view.resultLevel()).isEqualTo(CefrLevel.B1);
        assertThat(view.provisionalLevel()).isNull();
        assertThat(view.scoredAt()).isEqualTo(NOW);
    }

    @Test
    void latestReportsASkippedSpeakingSection() {
        conversions();
        when(userDirectory.requireCurrentUserId()).thenReturn(learner);
        when(sittings.latestFull(learner, "LEVEL_CHECK"))
                .thenReturn(Optional.of(sitting("SCORED", List.of(section("READING", "8", "SUBMITTED"),
                        section("LISTENING", "6", "SUBMITTED"), section("SPEAKING", null, "SKIPPED")))));

        var view = service.latest().orElseThrow();

        assertThat(view.speakingSkipped()).isTrue();
        assertThat(view.resultLevel()).isEqualTo(CefrLevel.B1);
    }

    private static LearnerGoalReader.Goal goal(boolean certificateLearner) {
        return goal(certificateLearner, null);
    }

    private static LearnerGoalReader.Goal goal(boolean certificateLearner, String primaryPurpose) {
        return new LearnerGoalReader.Goal(UUID.randomUUID(), "B1", certificateLearner,
                certificateLearner ? "IELTS" : null, null, null, certificateLearner ? null : "B2", null, 60, List.of(),
                primaryPurpose, List.of());
    }

    @Test
    void asksForAPaperWrittenForThePurposeTheLearnerPutFirst() {
        when(userDirectory.requireCurrentUserId()).thenReturn(learner);
        when(goalReader.read(learner)).thenReturn(Optional.of(goal(false, "TRAVEL")));
        when(sittings.latestFull(learner, "LEVEL_CHECK")).thenReturn(Optional.empty());
        when(sittings.examIdsOfFullSittings(learner, "LEVEL_CHECK")).thenReturn(List.of());
        when(catalogue.levelCheckPaper("TRAVEL", List.of())).thenReturn(Optional.of(paper));
        when(starter.start(paper)).thenReturn(new FullAttemptStarter.Started(attempt, paper, false));

        assertThat(service.start().examId()).isEqualTo(paper);
    }

    @Test
    void aCertificateLearnerIsRefusedAndNoAttemptIsStarted() {
        when(userDirectory.requireCurrentUserId()).thenReturn(learner);
        when(goalReader.read(learner)).thenReturn(Optional.of(goal(true)));

        assertThatThrownBy(service::start).isInstanceOf(BadRequestException.class).hasFieldOrPropertyWithValue("code",
                "LEVEL_CHECK_NOT_FOR_CERTIFICATE");
        verify(starter, never()).start(any());
    }

    @Test
    void aLevelLearnerAndALearnerWithoutAGoalMayStart() {
        when(userDirectory.requireCurrentUserId()).thenReturn(learner);
        when(sittings.latestFull(learner, "LEVEL_CHECK")).thenReturn(Optional.empty());
        when(sittings.examIdsOfFullSittings(learner, "LEVEL_CHECK")).thenReturn(List.of());
        when(catalogue.levelCheckPaper(null, List.of())).thenReturn(Optional.of(paper));
        when(starter.start(paper)).thenReturn(new FullAttemptStarter.Started(attempt, paper, false));

        when(goalReader.read(learner)).thenReturn(Optional.of(goal(false)));
        assertThat(service.start().examAttemptId()).isEqualTo(attempt);

        when(goalReader.read(learner)).thenReturn(Optional.empty());
        assertThat(service.start().examAttemptId()).isEqualTo(attempt);
    }
}
