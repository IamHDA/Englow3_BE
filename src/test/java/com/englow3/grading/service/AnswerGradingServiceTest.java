package com.englow3.grading.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.startsWith;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.test.util.ReflectionTestUtils;

import com.englow3.ai.api.AiJobQueue;
import com.englow3.grading.api.AnswerGraded;
import com.englow3.grading.api.AnswerGrader;
import com.englow3.grading.dto.command.AssignReviewerCommand;
import com.englow3.grading.dto.command.CorrectGradingCommand;
import com.englow3.grading.dto.command.MarkGradingCommand;
import com.englow3.grading.dto.command.RequestAiDraftCommand;
import com.englow3.grading.entity.AnswerGrading;
import com.englow3.grading.entity.AnswerGradingStatus;
import com.englow3.grading.entity.AnswerReviewAssignment;
import com.englow3.grading.entity.GradingSkill;
import com.englow3.grading.query.GradingReviewQuery;
import com.englow3.grading.repository.AnswerGradingRepository;
import com.englow3.grading.repository.AnswerReviewAssignmentRepository;
import com.englow3.shared.error.BadRequestException;
import com.englow3.shared.error.ConflictException;
import com.englow3.shared.error.DomainException;
import com.englow3.shared.error.ForbiddenException;
import com.englow3.shared.error.NotFoundException;
import tools.jackson.databind.JsonNode;
import com.englow3.shared.security.CurrentUser;
import com.englow3.user.api.UserDirectory;
import tools.jackson.databind.json.JsonMapper;

class AnswerGradingServiceTest {
    private static final Instant NOW = Instant.parse("2026-11-29T10:00:00Z");
    private static final String REPORT = """
            {"criteria":[{"key":"TASK_RESPONSE","score":7,"feedback":"a"},
            {"key":"COHERENCE_COHESION","score":6,"feedback":"b"},
            {"key":"LEXICAL_RESOURCE","score":6,"feedback":"c"},
            {"key":"GRAMMATICAL_RANGE","score":6,"feedback":"d"}],
            "summary":"s","strengths":[],"improvements":[]}
            """;

    private final AnswerGradingRepository answerGradingRepo = mock(AnswerGradingRepository.class);
    private final AiJobQueue queue = mock(AiJobQueue.class);
    private final ApplicationEventPublisher events = mock(ApplicationEventPublisher.class);
    private final AnswerReviewAssignmentRepository answerReviewAssignmentRepo = mock(
            AnswerReviewAssignmentRepository.class);
    private final UserDirectory users = mock(UserDirectory.class);
    private final CurrentUser currentUser = mock(CurrentUser.class);
    private final GradingReviewQuery reviewQuery = mock(GradingReviewQuery.class);
    private final AnswerGradingService service = new AnswerGradingService(answerGradingRepo, queue,
            JsonMapper.builderWithJackson2Defaults().build(), Clock.fixed(NOW, ZoneOffset.UTC), events,
            answerReviewAssignmentRepo, users, currentUser, reviewQuery);

    private final UUID answerId = UUID.randomUUID();
    private final UUID learner = UUID.randomUUID();
    private final UUID author = UUID.randomUUID();
    private final UUID reviewer = UUID.randomUUID();
    private final UUID administrator = UUID.randomUUID();

    private AnswerGrader.Request request() {
        return new AnswerGrader.Request(answerId, learner, author, "WRITING", "{\"title\":\"Opinion\"}", "My essay",
                null);
    }

    private AnswerGrading queuedGrading(UUID promptAuthor) {
        AnswerGrading grading = AnswerGrading.request(answerId, learner, promptAuthor, GradingSkill.WRITING,
                "{\"title\":\"Opinion\"}", "My essay", null, NOW);
        when(answerGradingRepo.lockLatestByAnswerId(answerId)).thenReturn(Optional.of(grading));
        return grading;
    }

    private AnswerGrading gradingWaitingForAPerson(UUID promptAuthor) {
        AnswerGrading grading = queuedGrading(promptAuthor);
        grading.sendToReview();
        return grading;
    }

    private AnswerReviewAssignment assignedTo(AnswerGrading grading, UUID assignee) {
        AnswerReviewAssignment assignment = AnswerReviewAssignment.assign(grading, assignee, administrator, "Trained",
                NOW.minusSeconds(60));
        when(answerReviewAssignmentRepo.findByGradingIdAndEndedAtIsNull(grading.getId()))
                .thenReturn(Optional.of(assignment));
        return assignment;
    }

    private void signedInAs(String role) {
        when(currentUser.hasRole(role)).thenReturn(true);
    }

    private MarkGradingCommand mark(UUID by) {
        return new MarkGradingCommand(answerId, 1, by, REPORT, null, "Reasoned");
    }

    private AnswerGrader.Request speakingRequest() {
        return new AnswerGrader.Request(answerId, learner, author, "SPEAKING", "{\"title\":\"Talk\"}", null,
                "rec/a.wav");
    }

    private void markAutomatically(boolean writing, boolean speaking) {
        ReflectionTestUtils.setField(service, "aiEnabled", true);
        ReflectionTestUtils.setField(service, "automaticWriting", writing);
        ReflectionTestUtils.setField(service, "automaticSpeaking", speaking);
    }

    private void allowanceLeft(boolean left) {
        when(queue.hasDailyAllowance(learner)).thenReturn(left);
    }

    private AnswerGrading savedGrading() {
        ArgumentCaptor<AnswerGrading> saved = ArgumentCaptor.forClass(AnswerGrading.class);
        verify(answerGradingRepo).save(saved.capture());
        return saved.getValue();
    }

    private JsonNode enqueuedPayload(AnswerGrading grading) throws Exception {
        ArgumentCaptor<String> payload = ArgumentCaptor.forClass(String.class);
        verify(queue).enqueueAnswerGrading(eq(grading.getId()), payload.capture(), eq("grading:" + grading.getId()),
                eq("productive-v1"), eq(learner));
        return JsonMapper.builderWithJackson2Defaults().build().readTree(payload.getValue());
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

    private AnswerGrading waitingGrading() {
        AnswerGrading grading = mock(AnswerGrading.class);
        when(grading.getId()).thenReturn(UUID.randomUUID());
        when(grading.getAnswerId()).thenReturn(answerId);
        when(grading.getSkill()).thenReturn(GradingSkill.WRITING);
        return grading;
    }

    private AnswerGrading gradingAtRevision(UUID answer, int revision) {
        AnswerGrading grading = mock(AnswerGrading.class);
        when(grading.getAnswerId()).thenReturn(answer);
        when(grading.getRevision()).thenReturn(revision);
        when(grading.getStatus()).thenReturn(AnswerGradingStatus.COMPLETED);
        return grading;
    }

    @Test
    void aWritingRequestIsQueuedForTheAiWhenAutomaticMarkingIsOn() throws Exception {
        markAutomatically(true, false);
        allowanceLeft(true);
        when(answerGradingRepo.findFirstByAnswerIdOrderByRevisionDesc(answerId)).thenReturn(Optional.empty());

        service.request(request());

        AnswerGrading grading = savedGrading();
        assertThat(grading.getAnswerId()).isEqualTo(answerId);
        assertThat(grading.getSubmittedBy()).isEqualTo(learner);
        assertThat(grading.getPromptAuthorId()).isEqualTo(author);
        assertThat(grading.getSkill()).isEqualTo(GradingSkill.WRITING);
        assertThat(grading.getStatus()).isEqualTo(AnswerGradingStatus.QUEUED);
        assertThat(grading.getCreatedAt()).isEqualTo(NOW);
        JsonNode payload = enqueuedPayload(grading);
        assertThat(payload.path("gradingId").asString()).isEqualTo(grading.getId().toString());
        assertThat(payload.path("skill").asString()).isEqualTo("WRITING");
        assertThat(payload.path("promptSnapshot").asString()).isEqualTo("{\"title\":\"Opinion\"}");
        assertThat(payload.path("answerText").asString()).isEqualTo("My essay");
        assertThat(payload.path("objectKey").isNull()).isTrue();
    }

    @Test
    void aSpeakingRequestCarriesItsRecordingKeyToTheAi() throws Exception {
        markAutomatically(false, true);
        allowanceLeft(true);
        when(answerGradingRepo.findFirstByAnswerIdOrderByRevisionDesc(answerId)).thenReturn(Optional.empty());

        service.request(speakingRequest());

        AnswerGrading grading = savedGrading();
        assertThat(grading.getStatus()).isEqualTo(AnswerGradingStatus.QUEUED);
        JsonNode payload = enqueuedPayload(grading);
        assertThat(payload.path("skill").asString()).isEqualTo("SPEAKING");
        assertThat(payload.path("objectKey").asString()).isEqualTo("rec/a.wav");
        assertThat(payload.path("answerText").isNull()).isTrue();
    }

    @Test
    void withoutAutomaticMarkingTheRequestGoesStraightToAPersonAndSpendsNoAllowance() {
        when(answerGradingRepo.findFirstByAnswerIdOrderByRevisionDesc(answerId)).thenReturn(Optional.empty());

        service.request(request());

        assertThat(savedGrading().getStatus()).isEqualTo(AnswerGradingStatus.NEEDS_REVIEW);
        verifyNoInteractions(queue);
    }

    @Test
    void theSkillsOwnFlagDecidesWhetherItIsMarkedAutomatically() {
        markAutomatically(false, true);
        when(answerGradingRepo.findFirstByAnswerIdOrderByRevisionDesc(answerId)).thenReturn(Optional.empty());

        service.request(request());

        assertThat(savedGrading().getStatus()).isEqualTo(AnswerGradingStatus.NEEDS_REVIEW);
        verifyNoInteractions(queue);
    }

    @Test
    void switchingTheAiOffSendsEverythingToAPerson() {
        markAutomatically(true, true);
        ReflectionTestUtils.setField(service, "aiEnabled", false);
        when(answerGradingRepo.findFirstByAnswerIdOrderByRevisionDesc(answerId)).thenReturn(Optional.empty());

        service.request(speakingRequest());

        assertThat(savedGrading().getStatus()).isEqualTo(AnswerGradingStatus.NEEDS_REVIEW);
        verifyNoInteractions(queue);
    }

    @Test
    void aRequestWithAllowanceLeftIsQueuedUnderTheLearnersBudgetLock() {
        markAutomatically(true, true);
        allowanceLeft(true);
        when(answerGradingRepo.findFirstByAnswerIdOrderByRevisionDesc(answerId)).thenReturn(Optional.empty());

        service.request(request());

        InOrder order = inOrder(queue);
        order.verify(queue).lockBudget(learner);
        order.verify(queue).hasDailyAllowance(learner);
        order.verify(queue).enqueueAnswerGrading(any(), anyString(), anyString(), anyString(), eq(learner));
        assertThat(savedGrading().getStatus()).isEqualTo(AnswerGradingStatus.QUEUED);
    }

    @Test
    void aRequestWhenTheAllowanceIsSpentGoesToAPersonAndEnqueuesNoAiJob() {
        markAutomatically(true, true);
        allowanceLeft(false);
        when(answerGradingRepo.findFirstByAnswerIdOrderByRevisionDesc(answerId)).thenReturn(Optional.empty());

        service.request(speakingRequest());

        assertThat(savedGrading().getStatus()).isEqualTo(AnswerGradingStatus.NEEDS_REVIEW);
        verify(queue, never()).enqueueAnswerGrading(any(), any(), any(), any(), any());
    }

    @Test
    void requestingAnAnswerThatAlreadyHasAGradingChangesNothingAndSpendsNothing() {
        markAutomatically(true, true);
        when(answerGradingRepo.findFirstByAnswerIdOrderByRevisionDesc(answerId))
                .thenReturn(Optional.of(mock(AnswerGrading.class)));

        service.request(request());

        verify(answerGradingRepo, never()).save(any());
        verifyNoInteractions(queue);
    }

    @Test
    void anAiResultIsRecordedAndAnnounced() {
        AnswerGrading grading = waitingGrading();
        when(answerGradingRepo.lockById(grading.getId())).thenReturn(Optional.of(grading));
        when(grading.completeByAi(anyString(), any(), any(), any())).thenReturn(true);

        service.recordResult(grading.getId(), REPORT, "heard");

        ArgumentCaptor<BigDecimal> overall = ArgumentCaptor.forClass(BigDecimal.class);
        verify(grading).completeByAi(anyString(), overall.capture(), eq("heard"), eq(NOW));
        assertThat(overall.getValue()).isEqualByComparingTo("6.5");
        verify(events).publishEvent(new AnswerGraded(answerId));
    }

    @Test
    void anAiResultOnlyDraftsWhenATeacherMustConfirmIt() {
        ReflectionTestUtils.setField(service, "aiRequiresReview", true);
        AnswerGrading grading = waitingGrading();
        when(answerGradingRepo.lockById(grading.getId())).thenReturn(Optional.of(grading));

        service.recordResult(grading.getId(), REPORT, "heard");

        ArgumentCaptor<BigDecimal> overall = ArgumentCaptor.forClass(BigDecimal.class);
        verify(grading).draftByAi(anyString(), overall.capture(), eq("heard"), eq(NOW));
        assertThat(overall.getValue()).isEqualByComparingTo("6.5");
        verify(grading, never()).completeByAi(any(), any(), any(), any());
        verifyNoInteractions(events);
    }

    @Test
    void aDraftAskedForByAPersonStaysADraftEvenWhenTheAiMayOtherwiseDecide() {
        AnswerGrading grading = waitingGrading();
        when(grading.getStatus()).thenReturn(AnswerGradingStatus.NEEDS_REVIEW);
        when(answerGradingRepo.lockById(grading.getId())).thenReturn(Optional.of(grading));

        service.recordResult(grading.getId(), REPORT, null);

        verify(grading).draftByAi(anyString(), any(), any(), eq(NOW));
        verify(grading, never()).completeByAi(any(), any(), any(), any());
        verifyNoInteractions(events);
    }

    @Test
    void theResponsibleReviewerCanAskTheAiForADraftPaidFromTheirOwnAllowance() {
        signedInAs("STAFF");
        ReflectionTestUtils.setField(service, "aiEnabled", true);
        AnswerGrading grading = gradingWaitingForAPerson(author);
        when(queue.hasDailyAllowance(author)).thenReturn(true);

        service.requestAiDraft(new RequestAiDraftCommand(answerId, 1, author));

        verify(queue).lockBudget(author);
        verify(queue).enqueueAnswerGrading(eq(grading.getId()), anyString(),
                startsWith("grading:" + grading.getId() + ":draft:"), eq("productive-v1"), eq(author));
    }

    @Test
    void anAiDraftIsRefusedForSomeoneElsesGradingWithNoJobQueued() {
        signedInAs("STAFF");
        ReflectionTestUtils.setField(service, "aiEnabled", true);
        gradingWaitingForAPerson(author);

        assertThatThrownBy(() -> service.requestAiDraft(new RequestAiDraftCommand(answerId, 1, reviewer)))
                .isInstanceOf(ForbiddenException.class);

        verify(queue, never()).enqueueAnswerGrading(any(), any(), any(), any(), any());
    }

    @Test
    void anAiDraftIsRefusedWhenTheAiIsOffTheAllowanceIsSpentOrAJobIsAlreadyOpen() {
        signedInAs("STAFF");
        AnswerGrading grading = gradingWaitingForAPerson(author);

        ReflectionTestUtils.setField(service, "aiEnabled", false);
        assertThatThrownBy(() -> service.requestAiDraft(new RequestAiDraftCommand(answerId, 1, author)))
                .satisfies(thrown -> assertThat(((DomainException) thrown).getCode()).isEqualTo("AI_UNAVAILABLE"));

        ReflectionTestUtils.setField(service, "aiEnabled", true);
        when(queue.hasOpenJob("ANSWER_GRADING", grading.getId())).thenReturn(true);
        assertThatThrownBy(() -> service.requestAiDraft(new RequestAiDraftCommand(answerId, 1, author))).satisfies(
                thrown -> assertThat(((DomainException) thrown).getCode()).isEqualTo("AI_DRAFT_IN_PROGRESS"));

        when(queue.hasOpenJob("ANSWER_GRADING", grading.getId())).thenReturn(false);
        when(queue.hasDailyAllowance(author)).thenReturn(false);
        assertThatThrownBy(() -> service.requestAiDraft(new RequestAiDraftCommand(answerId, 1, author))).satisfies(
                thrown -> assertThat(((DomainException) thrown).getCode()).isEqualTo("AI_DAILY_LIMIT_REACHED"));

        verify(queue, never()).enqueueAnswerGrading(any(), any(), any(), any(), any());
    }

    @Test
    void aResultTheGradingIgnoredIsNotAnnouncedAgain() {
        AnswerGrading grading = waitingGrading();
        when(answerGradingRepo.lockById(grading.getId())).thenReturn(Optional.of(grading));
        when(grading.completeByAi(anyString(), any(), any(), any())).thenReturn(false);

        service.recordResult(grading.getId(), REPORT, null);

        verifyNoInteractions(events);
    }

    @Test
    void aResultForAGradingThatIsGoneIsDropped() {
        UUID gone = UUID.randomUUID();
        when(answerGradingRepo.lockById(gone)).thenReturn(Optional.empty());

        assertThatCode(() -> service.recordResult(gone, REPORT, null)).doesNotThrowAnyException();

        verifyNoInteractions(events);
    }

    @Test
    void anInvalidReportNeverReachesTheGrading() {
        AnswerGrading grading = waitingGrading();
        when(answerGradingRepo.lockById(grading.getId())).thenReturn(Optional.of(grading));

        assertThatThrownBy(() -> service.recordResult(grading.getId(), "{}", null))
                .isInstanceOf(BadRequestException.class);

        verify(grading, never()).completeByAi(any(), any(), any(), any());
        verifyNoInteractions(events);
    }

    @Test
    void theAiGivingUpIsHandedToTheGradingAndNotAnnounced() {
        AnswerGrading grading = waitingGrading();
        when(answerGradingRepo.lockById(grading.getId())).thenReturn(Optional.of(grading));

        service.fail(grading.getId());

        verify(grading).fail();
        verifyNoInteractions(events);
    }

    @Test
    void aGiveUpForAGradingThatIsGoneIsDropped() {
        UUID gone = UUID.randomUUID();
        when(answerGradingRepo.lockById(gone)).thenReturn(Optional.empty());

        assertThatCode(() -> service.fail(gone)).doesNotThrowAnyException();

        verifyNoInteractions(events);
    }

    @Test
    void aCorrectionIsSavedAsTheNewLatestGradingAndAnnounced() {
        UUID administrator = UUID.randomUUID();
        AnswerGrading latest = waitingGrading();
        when(latest.getRevision()).thenReturn(2);
        AnswerGrading correction = waitingGrading();
        when(answerGradingRepo.lockLatestByAnswerId(answerId)).thenReturn(Optional.of(latest));
        when(latest.correct(any(), anyString(), any(), anyString(), any())).thenReturn(correction);

        UUID corrected = service.correct(new CorrectGradingCommand(answerId, 2, administrator, REPORT, "Too harsh"));

        assertThat(corrected).isEqualTo(correction.getId());

        ArgumentCaptor<BigDecimal> overall = ArgumentCaptor.forClass(BigDecimal.class);
        verify(latest).correct(eq(administrator), anyString(), overall.capture(), eq("Too harsh"), eq(NOW));
        assertThat(overall.getValue()).isEqualByComparingTo("6.5");
        verify(answerGradingRepo).save(correction);
        verify(events).publishEvent(new AnswerGraded(answerId));
    }

    @Test
    void aCorrectionOfAnOutdatedRevisionIsRefused() {
        AnswerGrading latest = waitingGrading();
        when(latest.getRevision()).thenReturn(3);
        checksRevision(latest, 3);
        when(answerGradingRepo.lockLatestByAnswerId(answerId)).thenReturn(Optional.of(latest));

        assertThatThrownBy(
                () -> service.correct(new CorrectGradingCommand(answerId, 2, UUID.randomUUID(), REPORT, "note")))
                        .isInstanceOf(ConflictException.class)
                        .satisfies(thrown -> assertThat(((DomainException) thrown).getCode())
                                .isEqualTo("CONTENT_CHANGED"));

        verify(latest, never()).correct(any(), any(), any(), any(), any());
        verify(answerGradingRepo, never()).save(any());
        verifyNoInteractions(events);
    }

    @Test
    void anAnswerWithoutAGradingCannotBeCorrected() {
        when(answerGradingRepo.lockLatestByAnswerId(answerId)).thenReturn(Optional.empty());

        assertThatThrownBy(
                () -> service.correct(new CorrectGradingCommand(answerId, 1, UUID.randomUUID(), REPORT, "note")))
                        .isInstanceOf(NotFoundException.class);

        verifyNoInteractions(events);
    }

    @Test
    void currentGivesTheLatestRevisionOfEachAnswer() {
        UUID other = UUID.randomUUID();
        AnswerGrading firstMarking = gradingAtRevision(answerId, 1);
        AnswerGrading correction = gradingAtRevision(answerId, 2);
        AnswerGrading otherAnswer = gradingAtRevision(other, 1);
        when(answerGradingRepo.findByAnswerIdIn(Set.of(answerId, other)))
                .thenReturn(List.of(firstMarking, correction, otherAnswer));

        List<AnswerGrader.Grading> current = service.current(Set.of(answerId, other));

        assertThat(current).extracting(AnswerGrader.Grading::answerId, AnswerGrader.Grading::revision)
                .containsExactlyInAnyOrder(tuple(answerId, 2), tuple(other, 1));
    }

    @Test
    void currentOfNoAnswersAsksNothing() {
        assertThat(service.current(Set.of())).isEmpty();

        verifyNoInteractions(answerGradingRepo);
    }

    @Test
    void aGradingTheAiDidNotAnswerIsSentToAPerson() {
        AnswerGrading grading = queuedGrading(author);

        service.sendToReview(answerId);

        assertThat(grading.getStatus()).isEqualTo(AnswerGradingStatus.NEEDS_REVIEW);
    }

    @Test
    void anAnswerWithoutAGradingCannotBeSentToAPerson() {
        when(answerGradingRepo.lockLatestByAnswerId(answerId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.sendToReview(answerId)).isInstanceOf(NotFoundException.class);
    }

    private AssignReviewerCommand assign(UUID by, UUID to, UUID expectedAssignee) {
        return new AssignReviewerCommand(answerId, 1, expectedAssignee, to, by, "Trained");
    }

    private static String codeOf(Throwable thrown) {
        return ((DomainException) thrown).getCode();
    }

    @Test
    void anAdministratorAssignsAReviewer() {
        signedInAs("ADMIN");
        when(users.isBackOfficeUser(reviewer)).thenReturn(true);
        AnswerGrading grading = gradingWaitingForAPerson(author);

        service.assignReviewer(new AssignReviewerCommand(answerId, 1, null, reviewer, administrator, "  Trained  "));

        ArgumentCaptor<AnswerReviewAssignment> saved = ArgumentCaptor.forClass(AnswerReviewAssignment.class);
        verify(answerReviewAssignmentRepo).save(saved.capture());
        assertThat(saved.getValue().getGradingId()).isEqualTo(grading.getId());
        assertThat(saved.getValue().getReviewerId()).isEqualTo(reviewer);
        assertThat(saved.getValue().getAssignedBy()).isEqualTo(administrator);
        assertThat(saved.getValue().getNote()).isEqualTo("Trained");
        assertThat(saved.getValue().getCreatedAt()).isEqualTo(NOW);
        verify(answerReviewAssignmentRepo, never()).saveAndFlush(any());
    }

    @Test
    void movingAnAssignmentEndsTheOldOneBeforeTheNewOneIsSaved() {
        signedInAs("ADMIN");
        UUID newReviewer = UUID.randomUUID();
        when(users.isBackOfficeUser(newReviewer)).thenReturn(true);
        AnswerReviewAssignment previous = assignedTo(gradingWaitingForAPerson(author), reviewer);

        service.assignReviewer(
                new AssignReviewerCommand(answerId, 1, reviewer, newReviewer, administrator, "Reviewer is away"));

        assertThat(previous.getEndedAt()).isEqualTo(NOW);
        InOrder order = inOrder(answerReviewAssignmentRepo);
        order.verify(answerReviewAssignmentRepo).saveAndFlush(previous);
        ArgumentCaptor<AnswerReviewAssignment> saved = ArgumentCaptor.forClass(AnswerReviewAssignment.class);
        order.verify(answerReviewAssignmentRepo).save(saved.capture());
        assertThat(saved.getValue().getReviewerId()).isEqualTo(newReviewer);
    }

    @Test
    void assigningToTheReviewerWhoAlreadyHoldsItChangesNothing() {
        signedInAs("ADMIN");
        when(users.isBackOfficeUser(reviewer)).thenReturn(true);
        AnswerReviewAssignment held = assignedTo(gradingWaitingForAPerson(author), reviewer);

        service.assignReviewer(assign(administrator, reviewer, reviewer));

        assertThat(held.getEndedAt()).isNull();
        verify(answerReviewAssignmentRepo, never()).save(any());
        verify(answerReviewAssignmentRepo, never()).saveAndFlush(any());
    }

    @Test
    void anAssignmentThatIsRefusedLeavesTheHeldOneActive() {
        signedInAs("ADMIN");
        UUID newReviewer = UUID.randomUUID();
        when(users.isBackOfficeUser(newReviewer)).thenReturn(true);
        AnswerReviewAssignment held = assignedTo(gradingWaitingForAPerson(author), reviewer);

        assertThatThrownBy(() -> service
                .assignReviewer(new AssignReviewerCommand(answerId, 1, reviewer, newReviewer, administrator, " ")))
                        .isInstanceOf(BadRequestException.class)
                        .satisfies(thrown -> assertThat(codeOf(thrown)).isEqualTo("REVIEW_NOTE_REQUIRED"));

        assertThat(held.getEndedAt()).isNull();
        verify(answerReviewAssignmentRepo, never()).save(any());
        verify(answerReviewAssignmentRepo, never()).saveAndFlush(any());
    }

    @Test
    void anAssignmentIsRefusedWhenSomeoneElseHoldsTheGradingNow() {
        signedInAs("ADMIN");
        UUID newReviewer = UUID.randomUUID();
        when(users.isBackOfficeUser(newReviewer)).thenReturn(true);
        AnswerReviewAssignment held = assignedTo(gradingWaitingForAPerson(author), reviewer);

        assertThatThrownBy(() -> service.assignReviewer(assign(administrator, newReviewer, null)))
                .isInstanceOf(ConflictException.class)
                .satisfies(thrown -> assertThat(codeOf(thrown)).isEqualTo("CONTENT_CHANGED"));

        assertThat(held.getEndedAt()).isNull();
        verify(answerReviewAssignmentRepo, never()).save(any());
    }

    @Test
    void anAssignmentIsRefusedWhenTheCallerExpectedAHolderAndThereIsNone() {
        signedInAs("ADMIN");
        when(users.isBackOfficeUser(reviewer)).thenReturn(true);
        gradingWaitingForAPerson(author);

        assertThatThrownBy(() -> service.assignReviewer(assign(administrator, reviewer, UUID.randomUUID())))
                .isInstanceOf(ConflictException.class)
                .satisfies(thrown -> assertThat(codeOf(thrown)).isEqualTo("CONTENT_CHANGED"));

        verify(answerReviewAssignmentRepo, never()).save(any());
    }

    @Test
    void staffClaimAGradingWhoseNobodyHoldsAndWhosePromptTheyWrote() {
        signedInAs("STAFF");
        when(users.isBackOfficeUser(author)).thenReturn(true);
        gradingWaitingForAPerson(author);

        service.assignReviewer(assign(author, author, null));

        ArgumentCaptor<AnswerReviewAssignment> saved = ArgumentCaptor.forClass(AnswerReviewAssignment.class);
        verify(answerReviewAssignmentRepo).save(saved.capture());
        assertThat(saved.getValue().getReviewerId()).isEqualTo(author);
        assertThat(saved.getValue().getAssignedBy()).isEqualTo(author);
    }

    @Test
    void staffMayNotAssignSomeoneElse() {
        signedInAs("STAFF");
        gradingWaitingForAPerson(author);

        assertThatThrownBy(() -> service.assignReviewer(assign(author, reviewer, null)))
                .isInstanceOf(ForbiddenException.class)
                .satisfies(thrown -> assertThat(codeOf(thrown)).isEqualTo("ACCESS_DENIED"));

        verify(answerReviewAssignmentRepo, never()).save(any());
    }

    @Test
    void anyStaffMayClaimAGradingThatWaitsForAPersonAndNobodyHolds() {
        signedInAs("STAFF");
        when(users.isBackOfficeUser(reviewer)).thenReturn(true);
        gradingWaitingForAPerson(author);

        service.assignReviewer(assign(reviewer, reviewer, null));

        ArgumentCaptor<AnswerReviewAssignment> saved = ArgumentCaptor.forClass(AnswerReviewAssignment.class);
        verify(answerReviewAssignmentRepo).save(saved.capture());
        assertThat(saved.getValue().getReviewerId()).isEqualTo(reviewer);
    }

    @Test
    void staffMayNotClaimAGradingAnotherReviewerHolds() {
        signedInAs("STAFF");
        assignedTo(gradingWaitingForAPerson(author), author);

        assertThatThrownBy(() -> service.assignReviewer(assign(reviewer, reviewer, author)))
                .isInstanceOf(ForbiddenException.class)
                .satisfies(thrown -> assertThat(codeOf(thrown)).isEqualTo("ACCESS_DENIED"));

        verify(answerReviewAssignmentRepo, never()).save(any());
    }

    @Test
    void theAuthorLosesTheGradingToStaffWhoHoldItAndCannotAssignItAnyMore() {
        signedInAs("STAFF");
        assignedTo(gradingWaitingForAPerson(author), reviewer);

        assertThatThrownBy(() -> service.assignReviewer(assign(author, author, reviewer)))
                .isInstanceOf(ForbiddenException.class)
                .satisfies(thrown -> assertThat(codeOf(thrown)).isEqualTo("ACCESS_DENIED"));

        verify(answerReviewAssignmentRepo, never()).save(any());
    }

    @Test
    void theHolderKeepsTheGradingByAssigningItToThemselvesAgain() {
        signedInAs("STAFF");
        when(users.isBackOfficeUser(reviewer)).thenReturn(true);
        AnswerReviewAssignment held = assignedTo(gradingWaitingForAPerson(author), reviewer);

        service.assignReviewer(assign(reviewer, reviewer, reviewer));

        assertThat(held.getEndedAt()).isNull();
        verify(answerReviewAssignmentRepo, never()).save(any());
    }

    @Test
    void theLearnerWhoSubmittedItNeverSeesItInTheQueueEvenAsTheAuthor() {
        signedInAs("STAFF");
        gradingWaitingForAPerson(learner);

        assertThatThrownBy(() -> service.assignReviewer(assign(learner, learner, null)))
                .isInstanceOf(ForbiddenException.class)
                .satisfies(thrown -> assertThat(codeOf(thrown)).isEqualTo("ACCESS_DENIED"));
    }

    @Test
    void someoneWhoIsNotStaffCannotAssign() {
        assertThatThrownBy(() -> service.assignReviewer(assign(author, author, null)))
                .isInstanceOf(ForbiddenException.class)
                .satisfies(thrown -> assertThat(codeOf(thrown)).isEqualTo("ACCESS_DENIED"));

        verifyNoInteractions(answerGradingRepo, answerReviewAssignmentRepo);
    }

    @Test
    void aReviewerMustBeStaffOrAnAdministrator() {
        signedInAs("ADMIN");
        when(users.isBackOfficeUser(reviewer)).thenReturn(false);
        gradingWaitingForAPerson(author);

        assertThatThrownBy(() -> service.assignReviewer(assign(administrator, reviewer, null)))
                .isInstanceOf(BadRequestException.class)
                .satisfies(thrown -> assertThat(codeOf(thrown)).isEqualTo("REVIEWER_INVALID"));

        verify(answerReviewAssignmentRepo, never()).save(any());
    }

    @Test
    void theLearnerWhoSubmittedItCannotBeTheReviewer() {
        signedInAs("ADMIN");
        when(users.isBackOfficeUser(learner)).thenReturn(true);
        gradingWaitingForAPerson(author);

        assertThatThrownBy(() -> service.assignReviewer(assign(administrator, learner, null)))
                .isInstanceOf(BadRequestException.class)
                .satisfies(thrown -> assertThat(codeOf(thrown)).isEqualTo("REVIEWER_INVALID"));

        verify(answerReviewAssignmentRepo, never()).save(any());
    }

    @Test
    void aMissingReviewerIsInvalid() {
        signedInAs("ADMIN");
        gradingWaitingForAPerson(author);

        assertThatThrownBy(() -> service.assignReviewer(assign(administrator, null, null)))
                .isInstanceOf(BadRequestException.class)
                .satisfies(thrown -> assertThat(codeOf(thrown)).isEqualTo("REVIEWER_INVALID"));
    }

    @Test
    void anAssignmentOfAnOutdatedRevisionIsRefused() {
        signedInAs("ADMIN");
        when(users.isBackOfficeUser(reviewer)).thenReturn(true);
        gradingWaitingForAPerson(author);

        assertThatThrownBy(() -> service
                .assignReviewer(new AssignReviewerCommand(answerId, 2, null, reviewer, administrator, "note")))
                        .isInstanceOf(ConflictException.class)
                        .satisfies(thrown -> assertThat(codeOf(thrown)).isEqualTo("CONTENT_CHANGED"));

        verify(answerReviewAssignmentRepo, never()).save(any());
    }

    @Test
    void aGradingThatIsNoLongerWaitingForAPersonCannotBeAssigned() {
        signedInAs("ADMIN");
        when(users.isBackOfficeUser(reviewer)).thenReturn(true);
        AnswerGrading grading = gradingWaitingForAPerson(author);
        grading.completeByReviewer(administrator, "{}", new BigDecimal("6"), null, "done", NOW);

        assertThatThrownBy(() -> service.assignReviewer(assign(administrator, reviewer, null)))
                .isInstanceOf(ConflictException.class)
                .satisfies(thrown -> assertThat(codeOf(thrown)).isEqualTo("CONTENT_CHANGED"));

        verify(answerReviewAssignmentRepo, never()).save(any());
    }

    @Test
    void anAnswerWithoutAGradingCannotBeAssigned() {
        signedInAs("ADMIN");
        when(answerGradingRepo.lockLatestByAnswerId(answerId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.assignReviewer(assign(administrator, reviewer, null)))
                .isInstanceOf(NotFoundException.class);
    }

    @Test
    void theAssignedReviewerMarksTheGradingAndTheAssignmentEnds() {
        signedInAs("STAFF");
        AnswerGrading grading = gradingWaitingForAPerson(author);
        AnswerReviewAssignment held = assignedTo(grading, reviewer);

        service.markByReviewer(mark(reviewer));

        assertThat(grading.getStatus()).isEqualTo(AnswerGradingStatus.COMPLETED);
        assertThat(grading.getReviewerId()).isEqualTo(reviewer);
        assertThat(grading.getOverall()).isEqualByComparingTo("6.5");
        assertThat(grading.getGradedAt()).isEqualTo(NOW);
        assertThat(held.getEndedAt()).isEqualTo(NOW);
        verify(events).publishEvent(new AnswerGraded(answerId));
    }

    @Test
    void anUnassignedGradingIsMarkedByThePromptAuthor() {
        signedInAs("STAFF");
        AnswerGrading grading = gradingWaitingForAPerson(author);
        when(answerReviewAssignmentRepo.findByGradingIdAndEndedAtIsNull(grading.getId())).thenReturn(Optional.empty());

        service.markByReviewer(mark(author));

        assertThat(grading.getStatus()).isEqualTo(AnswerGradingStatus.COMPLETED);
        assertThat(grading.getReviewerId()).isEqualTo(author);
        verify(events).publishEvent(new AnswerGraded(answerId));
    }

    @Test
    void theAuthorLosesTheirClaimOnceSomeoneElseIsAssigned() {
        signedInAs("STAFF");
        AnswerGrading grading = gradingWaitingForAPerson(author);
        assignedTo(grading, reviewer);

        assertThatThrownBy(() -> service.markByReviewer(mark(author))).isInstanceOf(ForbiddenException.class)
                .satisfies(thrown -> assertThat(((DomainException) thrown).getCode()).isEqualTo("ACCESS_DENIED"));

        assertThat(grading.getStatus()).isEqualTo(AnswerGradingStatus.NEEDS_REVIEW);
        verifyNoInteractions(events);
    }

    @Test
    void staffWhoAreNotTheAuthorCannotMarkAnUnassignedGrading() {
        signedInAs("STAFF");
        AnswerGrading grading = gradingWaitingForAPerson(author);

        assertThatThrownBy(() -> service.markByReviewer(mark(reviewer))).isInstanceOf(ForbiddenException.class);

        assertThat(grading.getStatus()).isEqualTo(AnswerGradingStatus.NEEDS_REVIEW);
        verifyNoInteractions(events);
    }

    @Test
    void aGradingWithoutAKnownAuthorIsLeftToTheAssignedReviewerOrAnAdministrator() {
        signedInAs("STAFF");
        AnswerGrading grading = gradingWaitingForAPerson(null);

        assertThatThrownBy(() -> service.markByReviewer(mark(reviewer))).isInstanceOf(ForbiddenException.class);

        assertThat(grading.getStatus()).isEqualTo(AnswerGradingStatus.NEEDS_REVIEW);
    }

    @Test
    void anAdministratorMarksAGradingAssignedToSomeoneElse() {
        signedInAs("ADMIN");
        AnswerGrading grading = gradingWaitingForAPerson(author);
        AnswerReviewAssignment held = assignedTo(grading, reviewer);

        service.markByReviewer(mark(administrator));

        assertThat(grading.getStatus()).isEqualTo(AnswerGradingStatus.COMPLETED);
        assertThat(grading.getReviewerId()).isEqualTo(administrator);
        assertThat(held.getEndedAt()).isEqualTo(NOW);
        verify(events).publishEvent(new AnswerGraded(answerId));
    }

    @Test
    void theAuthorFallbackDoesNotLetALearnerMarkTheirOwnAnswer() {
        signedInAs("STAFF");
        AnswerGrading grading = gradingWaitingForAPerson(learner);

        assertThatThrownBy(() -> service.markByReviewer(mark(learner))).isInstanceOf(ForbiddenException.class)
                .satisfies(thrown -> assertThat(((DomainException) thrown).getCode()).isEqualTo("ACCESS_DENIED"));

        assertThat(grading.getStatus()).isEqualTo(AnswerGradingStatus.NEEDS_REVIEW);
        verifyNoInteractions(events);
    }

    @Test
    void anAdministratorCannotMarkTheirOwnAnswerEither() {
        signedInAs("ADMIN");
        AnswerGrading grading = gradingWaitingForAPerson(author);
        AnswerReviewAssignment held = assignedTo(grading, reviewer);

        assertThatThrownBy(() -> service.markByReviewer(mark(learner))).isInstanceOf(ForbiddenException.class)
                .satisfies(thrown -> assertThat(((DomainException) thrown).getCode()).isEqualTo("ACCESS_DENIED"));

        assertThat(held.getEndedAt()).isNull();
        verifyNoInteractions(events);
    }

    @Test
    void someoneWhoIsNotStaffCannotMark() {
        assertThatThrownBy(() -> service.markByReviewer(mark(author))).isInstanceOf(ForbiddenException.class);

        verifyNoInteractions(answerGradingRepo, answerReviewAssignmentRepo, events);
    }

    @Test
    void aMarkingOfAnOutdatedRevisionIsRefused() {
        signedInAs("STAFF");
        AnswerGrading grading = gradingWaitingForAPerson(author);

        assertThatThrownBy(
                () -> service.markByReviewer(new MarkGradingCommand(answerId, 2, author, REPORT, null, "Reasoned")))
                        .isInstanceOf(ConflictException.class)
                        .satisfies(thrown -> assertThat(((DomainException) thrown).getCode())
                                .isEqualTo("CONTENT_CHANGED"));

        assertThat(grading.getStatus()).isEqualTo(AnswerGradingStatus.NEEDS_REVIEW);
        verifyNoInteractions(events);
    }

    @Test
    void anInvalidReportLeavesTheGradingAndItsAssignmentAsTheyWere() {
        signedInAs("STAFF");
        AnswerGrading grading = gradingWaitingForAPerson(author);
        AnswerReviewAssignment held = assignedTo(grading, reviewer);

        assertThatThrownBy(
                () -> service.markByReviewer(new MarkGradingCommand(answerId, 1, reviewer, "{}", null, "Reasoned")))
                        .isInstanceOf(BadRequestException.class);

        assertThat(grading.getStatus()).isEqualTo(AnswerGradingStatus.NEEDS_REVIEW);
        assertThat(held.getEndedAt()).isNull();
        verifyNoInteractions(events);
    }

    @Test
    void anAnswerWithoutAGradingCannotBeMarked() {
        signedInAs("STAFF");
        when(answerGradingRepo.lockLatestByAnswerId(answerId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.markByReviewer(mark(author))).isInstanceOf(NotFoundException.class);

        verifyNoInteractions(events);
    }

    private AnswerGrading missingDraft() {
        markAutomatically(true, true);
        ReflectionTestUtils.setField(service, "queueScope", "testing");
        AnswerGrading grading = gradingWaitingForAPerson(author);
        when(answerGradingRepo.lockById(grading.getId())).thenReturn(Optional.of(grading));
        allowanceLeft(true);
        return grading;
    }

    @Test
    void theBackfillOffersAGradingThatNeverReachedTheAiOnTheLearnersAllowance() {
        AnswerGrading grading = missingDraft();

        assertThat(service.draftMissing(grading.getId())).isTrue();

        verify(queue).enqueueAnswerGrading(eq(grading.getId()), anyString(),
                eq("grading:" + grading.getId() + ":backfill:testing"), eq("productive-v1"), eq(learner));
    }

    @Test
    void theBackfillLeavesAGradingAloneWhenItsSkillIsNotMarkedAutomatically() {
        AnswerGrading grading = missingDraft();
        markAutomatically(false, true);

        assertThat(service.draftMissing(grading.getId())).isFalse();

        verify(queue, never()).enqueueAnswerGrading(any(), anyString(), anyString(), anyString(), any());
    }

    @Test
    void theBackfillLeavesAGradingATeacherAlreadyHolds() {
        AnswerGrading grading = missingDraft();
        assignedTo(grading, reviewer);

        assertThat(service.draftMissing(grading.getId())).isFalse();

        verify(queue, never()).enqueueAnswerGrading(any(), anyString(), anyString(), anyString(), any());
    }

    @Test
    void theBackfillSpendsNothingOnceTheLearnersAllowanceIsUsedUp() {
        AnswerGrading grading = missingDraft();
        allowanceLeft(false);

        assertThat(service.draftMissing(grading.getId())).isFalse();

        verify(queue, never()).enqueueAnswerGrading(any(), anyString(), anyString(), anyString(), any());
    }

    @Test
    void theBackfillLeavesAGradingTheAiAlreadyDrafted() {
        AnswerGrading grading = missingDraft();
        grading.draftByAi(REPORT, BigDecimal.valueOf(6), null, NOW);

        assertThat(service.draftMissing(grading.getId())).isFalse();

        verify(queue, never()).enqueueAnswerGrading(any(), anyString(), anyString(), anyString(), any());
    }

    @Test
    void theBackfillLooksForNothingWhileTheAiIsOff() {
        ReflectionTestUtils.setField(service, "aiEnabled", false);

        assertThat(service.gradingsMissingDraft(10)).isEmpty();

        verifyNoInteractions(reviewQuery);
    }

    @Test
    void theBackfillSkipsAnswersTooFreshToHaveReachedTheQueueYet() {
        ReflectionTestUtils.setField(service, "aiEnabled", true);
        ReflectionTestUtils.setField(service, "queueScope", "testing");
        UUID waiting = UUID.randomUUID();
        when(reviewQuery.awaitingFirstDraft("testing", NOW.minusSeconds(120), 10)).thenReturn(List.of(waiting));

        assertThat(service.gradingsMissingDraft(10)).containsExactly(waiting);
    }

    @Test
    void theAiMarkOfAPracticeAnswerIsItsResultEvenWhenTeachersConfirmOtherMarks() {
        ReflectionTestUtils.setField(service, "aiRequiresReview", true);
        AnswerGrading grading = queuedGrading(author);
        grading.letTheAiDecide();
        when(answerGradingRepo.lockById(grading.getId())).thenReturn(Optional.of(grading));

        service.recordResult(grading.getId(), REPORT, null);

        assertThat(grading.getStatus()).isEqualTo(AnswerGradingStatus.COMPLETED);
        verify(events).publishEvent(any(AnswerGraded.class));
    }

    @Test
    void aPracticeAnswerKeepsThatChoiceFromTheMomentItIsHandedIn() {
        markAutomatically(true, true);
        allowanceLeft(true);
        when(answerGradingRepo.findFirstByAnswerIdOrderByRevisionDesc(answerId)).thenReturn(Optional.empty());

        service.request(new AnswerGrader.Request(answerId, learner, author, "WRITING", "{}", "My essay", null, true));

        assertThat(savedGrading().isAiFinal()).isTrue();
    }

    @Test
    void aPracticeAnswerGoesToTheAiEvenWithAutomaticMarkingOffForItsSkill() {
        markAutomatically(false, false);
        allowanceLeft(true);
        when(answerGradingRepo.findFirstByAnswerIdOrderByRevisionDesc(answerId)).thenReturn(Optional.empty());

        service.request(new AnswerGrader.Request(answerId, learner, author, "WRITING", "{}", "My essay", null, true));

        verify(queue).enqueueAnswerGrading(any(), anyString(), anyString(), anyString(), eq(learner));
        assertThat(savedGrading().getStatus()).isEqualTo(AnswerGradingStatus.QUEUED);
    }
}
