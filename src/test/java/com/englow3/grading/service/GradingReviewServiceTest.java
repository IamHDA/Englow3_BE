package com.englow3.grading.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.test.util.ReflectionTestUtils;

import com.englow3.grading.dto.command.AssignReviewerCommand;
import com.englow3.grading.dto.command.CorrectGradingCommand;
import com.englow3.grading.dto.command.MarkGradingCommand;
import com.englow3.grading.dto.command.RequestAiDraftCommand;
import com.englow3.grading.dto.result.ReviewGradingResult;
import com.englow3.grading.entity.AnswerGrading;
import com.englow3.grading.entity.AnswerGradingStatus;
import com.englow3.grading.entity.GradingSkill;
import com.englow3.grading.query.GradingReviewQuery;
import com.englow3.grading.query.GradingReviewQuery.Row;
import com.englow3.grading.repository.AnswerGradingRepository;
import com.englow3.shared.error.BadRequestException;
import com.englow3.shared.error.ConflictException;
import com.englow3.shared.error.DomainException;
import com.englow3.shared.error.ForbiddenException;
import com.englow3.shared.error.NotFoundException;
import com.englow3.shared.security.CurrentUser;
import com.englow3.shared.storage.ObjectStorageClient;
import com.englow3.user.api.UserDirectory;

class GradingReviewServiceTest {
    private static final Instant NOW = Instant.parse("2026-12-02T10:00:00Z");

    private final GradingReviewQuery query = mock(GradingReviewQuery.class);
    private final AnswerGradingRepository answerGradingRepo = mock(AnswerGradingRepository.class);
    private final AnswerGradingService gradingService = mock(AnswerGradingService.class);
    private final UserDirectory users = mock(UserDirectory.class);
    private final CurrentUser currentUser = mock(CurrentUser.class);
    private final ObjectStorageClient storage = mock(ObjectStorageClient.class);
    private final GradingReviewService service = new GradingReviewService(query, answerGradingRepo, gradingService,
            users, currentUser, storage);

    private final UUID actor = UUID.randomUUID();
    private final UUID gradingId = UUID.randomUUID();
    private final UUID answerId = UUID.randomUUID();
    private final UUID reviewer = UUID.randomUUID();

    {
        ReflectionTestUtils.setField(service, "speakingBucket", "speaking");
        when(users.requireCurrentUserId()).thenReturn(actor);
    }

    private Row row(UUID id, String audioKey, boolean visible) {
        return new Row(id, answerId, UUID.randomUUID(), audioKey == null ? "WRITING" : "SPEAKING", 1, "NEEDS_REVIEW",
                "{}", audioKey == null ? "essay" : null, audioKey, null, null, null, reviewer, null, null, NOW, null,
                null, null, null, null, visible);
    }

    private AnswerGrading existing(int revision) {
        AnswerGrading grading = mock(AnswerGrading.class);
        when(grading.getAnswerId()).thenReturn(answerId);
        when(grading.getRevision()).thenReturn(revision);
        checksRevision(grading, revision);
        when(answerGradingRepo.findById(gradingId)).thenReturn(Optional.of(grading));
        return grading;
    }

    /** The mock keeps the entity's revision check, so the service is seen to stop on a stale revision. */
    private static void checksRevision(AnswerGrading grading, int revision) {
        doAnswer(call -> {
            if ((int) call.getArgument(0) != revision) {
                throw new ConflictException("CONTENT_CHANGED", "The grading changed. Reload and try again");
            }
            return null;
        }).when(grading).requireRevision(anyInt());
    }

    private static String codeOf(Throwable thrown) {
        return ((DomainException) thrown).getCode();
    }

    @Test
    void theDetailCarriesWhatTheAiDraftedForTheTeacherOnly() {
        UUID id = UUID.randomUUID();
        Row drafted = new Row(id, answerId, UUID.randomUUID(), "WRITING", 1, "NEEDS_REVIEW", "{}", "essay", null, null,
                null, null, reviewer, null, null, NOW, null, "{\"overall\":6.5}", null, new BigDecimal("6.5"), NOW,
                true);
        when(query.find(id, actor, false)).thenReturn(Optional.of(drafted));

        ReviewGradingResult detail = service.detail(id);

        assertThat(detail.aiDraft().overall()).isEqualByComparingTo("6.5");
        assertThat(detail.aiDraft().report()).isEqualTo("{\"overall\":6.5}");
        assertThat(detail.overall()).isNull();
        assertThat(detail.report()).isNull();
    }

    @Test
    void aGradingTheAiNeverDraftedHasNoAiDraft() {
        UUID id = UUID.randomUUID();
        when(query.find(id, actor, false)).thenReturn(Optional.of(row(id, null, true)));

        assertThat(service.detail(id).aiDraft()).isNull();
    }

    @Test
    void reviewersAreTheBackOfficeUsers() {
        UserDirectory.StaffMember member = new UserDirectory.StaffMember(reviewer, "Linh");
        when(users.backOfficeUsers()).thenReturn(List.of(member));

        assertThat(service.reviewers()).containsExactly(member);
    }

    @Test
    void theListDefaultsToGradingsWaitingForAPerson() {
        when(query.page(any(), eq(false), any(), any(), anyInt(), anyInt()))
                .thenReturn(new PageImpl<>(List.of(), PageRequest.of(0, 20), 0));

        service.list(null, null, 0, 20);

        verify(query).page(actor, false, AnswerGradingStatus.NEEDS_REVIEW, null, 0, 20);
    }

    @Test
    void theListNarrowsToWritingOrSpeakingWhenAsked() {
        when(query.page(any(), eq(false), any(), any(), anyInt(), anyInt()))
                .thenReturn(new PageImpl<>(List.of(), PageRequest.of(0, 20), 0));

        service.list(null, "SPEAKING", 0, 20);
        service.list(null, "WRITING", 0, 20);
        service.list(null, " ", 0, 20);

        verify(query).page(actor, false, AnswerGradingStatus.NEEDS_REVIEW, GradingSkill.SPEAKING, 0, 20);
        verify(query).page(actor, false, AnswerGradingStatus.NEEDS_REVIEW, GradingSkill.WRITING, 0, 20);
        verify(query).page(actor, false, AnswerGradingStatus.NEEDS_REVIEW, null, 0, 20);
    }

    @Test
    void anUnknownSkillIsRefusedBeforeAnythingIsRead() {
        assertThatThrownBy(() -> service.list(null, "LISTENING", 0, 20)).isInstanceOf(BadRequestException.class)
                .satisfies(thrown -> assertThat(codeOf(thrown)).isEqualTo("GRADING_SKILL_INVALID"));

        verifyNoInteractions(query);
    }

    @Test
    void anUnknownStatusIsRefusedBeforeAnythingIsRead() {
        assertThatThrownBy(() -> service.list("DONE", null, 0, 20)).isInstanceOf(BadRequestException.class)
                .satisfies(thrown -> assertThat(codeOf(thrown)).isEqualTo("GRADING_STATUS_INVALID"));

        verifyNoInteractions(query);
    }

    @Test
    void anAdministratorAsksForEverything() {
        when(currentUser.hasRole("ADMIN")).thenReturn(true);
        when(query.page(any(), eq(true), any(), any(), anyInt(), anyInt()))
                .thenReturn(new PageImpl<>(List.of(), PageRequest.of(0, 20), 0));

        service.list("COMPLETED", null, 0, 20);

        verify(query).page(actor, true, AnswerGradingStatus.COMPLETED, null, 0, 20);
    }

    @Test
    void thePageSizeIsKeptBetweenOneAndAHundredAndThePageAtZeroOrMore() {
        when(query.page(any(), eq(false), any(), any(), anyInt(), anyInt()))
                .thenReturn(new PageImpl<>(List.of(), PageRequest.of(0, 20), 0));

        service.list(null, null, -3, 0);
        service.list(null, null, 2, 1000);

        verify(query).page(actor, false, AnswerGradingStatus.NEEDS_REVIEW, null, 0, 1);
        verify(query).page(actor, false, AnswerGradingStatus.NEEDS_REVIEW, null, 2, 100);
    }

    @Test
    void onlyTheRowsOfThePageAreSignedAndOnlySpeakingOnesHaveALink() throws Exception {
        UUID speaking = UUID.randomUUID();
        when(query.page(any(), eq(false), any(), any(), anyInt(), anyInt())).thenReturn(new PageImpl<>(
                List.of(row(speaking, "rec/a.wav", true), row(gradingId, null, true)), PageRequest.of(0, 20), 41));
        when(storage.presignGet("speaking", "rec/a.wav", Duration.ofMinutes(10)))
                .thenReturn(URI.create("https://files.example/rec/a.wav?sig=1").toURL());

        var page = service.list(null, null, 0, 20);

        assertThat(page.getTotalElements()).isEqualTo(41);
        assertThat(page.getContent()).extracting(ReviewGradingResult::audioUrl)
                .containsExactly("https://files.example/rec/a.wav?sig=1", null);
        verify(storage).presignGet(any(), any(), any());
    }

    @Test
    void aGradingInTheCallersQueueIsShown() {
        when(query.find(gradingId, actor, false)).thenReturn(Optional.of(row(gradingId, null, true)));

        ReviewGradingResult shown = service.detail(gradingId);

        assertThat(shown.id()).isEqualTo(gradingId);
        assertThat(shown.assignedTo()).isEqualTo(reviewer);
        assertThat(shown.audioUrl()).isNull();
    }

    @Test
    void aMissingGradingIsNotFound() {
        when(query.find(gradingId, actor, false)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.detail(gradingId)).isInstanceOf(NotFoundException.class)
                .satisfies(thrown -> assertThat(codeOf(thrown)).isEqualTo("NOT_FOUND"));
    }

    @Test
    void aGradingOutsideTheCallersQueueIsForbidden() {
        when(query.find(gradingId, actor, false)).thenReturn(Optional.of(row(gradingId, null, false)));

        assertThatThrownBy(() -> service.detail(gradingId)).isInstanceOf(ForbiddenException.class)
                .satisfies(thrown -> assertThat(codeOf(thrown)).isEqualTo("ACCESS_DENIED"));
    }

    @Test
    void anAdministratorSeesAnyGrading() {
        when(currentUser.hasRole("ADMIN")).thenReturn(true);
        when(query.find(gradingId, actor, true)).thenReturn(Optional.of(row(gradingId, null, true)));

        assertThat(service.detail(gradingId).id()).isEqualTo(gradingId);
    }

    @Test
    void assigningHandsTheAnswersLatestGradingToTheWriteAndReturnsTheView() {
        existing(1);
        when(query.find(gradingId, actor, true)).thenReturn(Optional.of(row(gradingId, null, true)));

        ReviewGradingResult result = service.assign(gradingId, 1, null, reviewer, "Take this");

        verify(gradingService)
                .assignReviewer(new AssignReviewerCommand(answerId, 1, null, reviewer, actor, "Take this"));
        assertThat(result.id()).isEqualTo(gradingId);
    }

    @Test
    void assigningARevisionThatIsNotTheRowsOwnIsRefusedWithoutWriting() {
        existing(2);

        assertThatThrownBy(() -> service.assign(gradingId, 1, null, reviewer, "note"))
                .isInstanceOf(ConflictException.class)
                .satisfies(thrown -> assertThat(codeOf(thrown)).isEqualTo("CONTENT_CHANGED"));

        verifyNoInteractions(gradingService);
    }

    @Test
    void assigningAMissingGradingIsNotFound() {
        when(answerGradingRepo.findById(gradingId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.assign(gradingId, 1, null, reviewer, "note"))
                .isInstanceOf(NotFoundException.class)
                .satisfies(thrown -> assertThat(codeOf(thrown)).isEqualTo("NOT_FOUND"));

        verifyNoInteractions(gradingService);
    }

    @Test
    void reviewingMarksTheGradingAsTheCallerAndReturnsTheView() {
        existing(1);
        when(query.find(gradingId, actor, true)).thenReturn(Optional.of(row(gradingId, null, true)));

        service.review(gradingId, 1, "{\"report\":1}", "heard", "Fine");

        verify(gradingService)
                .markByReviewer(new MarkGradingCommand(answerId, 1, actor, "{\"report\":1}", "heard", "Fine"));
    }

    @Test
    void askingForAnAiDraftHandsTheGradingToTheGradingServiceAsTheCaller() {
        existing(1);
        when(query.find(gradingId, actor, true)).thenReturn(Optional.of(row(gradingId, null, true)));

        service.requestAiDraft(gradingId, 1);

        verify(gradingService).requestAiDraft(new RequestAiDraftCommand(answerId, 1, actor));
    }

    @Test
    void askingForAnAiDraftOnARevisionThatIsNotTheRowsOwnIsRefusedWithoutQueueing() {
        existing(2);

        assertThatThrownBy(() -> service.requestAiDraft(gradingId, 1)).isInstanceOf(ConflictException.class);

        verifyNoInteractions(gradingService);
    }

    @Test
    void reviewingARevisionThatIsNotTheRowsOwnIsRefusedWithoutWriting() {
        existing(2);

        assertThatThrownBy(() -> service.review(gradingId, 1, "{}", null, "note")).isInstanceOf(ConflictException.class)
                .satisfies(thrown -> assertThat(codeOf(thrown)).isEqualTo("CONTENT_CHANGED"));

        verifyNoInteractions(gradingService);
    }

    @Test
    void anAdministratorCorrectsAndGetsTheNewRevision() {
        when(currentUser.hasRole("ADMIN")).thenReturn(true);
        existing(1);
        UUID correction = UUID.randomUUID();
        when(gradingService.correct(any())).thenReturn(correction);
        when(query.find(correction, actor, true)).thenReturn(Optional.of(row(correction, null, true)));

        ReviewGradingResult result = service.correct(gradingId, 1, "{\"report\":1}", "Too harsh");

        verify(gradingService).correct(new CorrectGradingCommand(answerId, 1, actor, "{\"report\":1}", "Too harsh"));
        assertThat(result.id()).isEqualTo(correction);
    }

    @Test
    void staffCannotCorrect() {
        assertThatThrownBy(() -> service.correct(gradingId, 1, "{}", "note")).isInstanceOf(ForbiddenException.class)
                .satisfies(thrown -> assertThat(codeOf(thrown)).isEqualTo("ACCESS_DENIED"));

        verifyNoInteractions(gradingService, answerGradingRepo);
    }

    @Test
    void correctingARevisionThatIsNotTheRowsOwnIsRefusedWithoutWriting() {
        when(currentUser.hasRole("ADMIN")).thenReturn(true);
        existing(2);

        assertThatThrownBy(() -> service.correct(gradingId, 1, "{}", "note")).isInstanceOf(ConflictException.class)
                .satisfies(thrown -> assertThat(codeOf(thrown)).isEqualTo("CONTENT_CHANGED"));

        verify(gradingService, never()).correct(any());
    }
}
