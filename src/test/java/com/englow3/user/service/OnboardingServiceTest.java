package com.englow3.user.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anySet;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import com.englow3.shared.error.BadRequestException;
import com.englow3.shared.error.ConflictException;
import com.englow3.shared.error.NotFoundException;
import com.englow3.shared.security.CurrentUser;
import com.englow3.shared.time.StudyCalendar;
import com.englow3.user.dto.command.SelectLearningPurposesCommand;
import com.englow3.user.dto.command.SetCertificateTargetCommand;
import com.englow3.user.dto.command.SetCurrentLevelCommand;
import com.englow3.user.dto.command.SetLearningGoalCommand;
import com.englow3.user.entity.CertificateLevel;
import com.englow3.user.entity.CertificateType;
import com.englow3.user.entity.LearnerProfile;
import com.englow3.user.entity.LearningPurpose;
import com.englow3.user.entity.OnboardingStep;
import com.englow3.user.entity.User;
import com.englow3.user.repository.LearnerProfileRepository;
import com.englow3.user.repository.UserRepository;

/**
 * Orchestration only. The rules inside User are covered by UserTest - this class asserts which entity call the service
 * makes, with which arguments, and how the flow branches.
 */
class OnboardingServiceTest {
    private static final int CERTIFICATE_PURPOSE_ID = 1;

    private static final int COMMUNICATION_PURPOSE_ID = 2;

    private final UserRepository userRepo = mock(UserRepository.class);

    private final LearnerProfileRepository learnerProfileRepo = mock(LearnerProfileRepository.class);

    private final CurrentUser currentUser = mock(CurrentUser.class);

    private final OnboardingService service = new OnboardingService(userRepo, learnerProfileRepo, currentUser,
            java.time.Clock.systemUTC(), new StudyCalendar(java.time.Clock.systemUTC(), "Asia/Ho_Chi_Minh"));

    private final UUID userId = UUID.randomUUID();

    private final User user = mock(User.class);

    private final LearnerProfile profile = LearnerProfile.forUser(UUID.randomUUID());

    @BeforeEach
    void authenticateAnExistingUser() {
        UUID authProviderId = UUID.randomUUID();
        when(currentUser.authProviderId()).thenReturn(authProviderId);
        when(userRepo.findByAuthProviderId(authProviderId)).thenReturn(Optional.of(user));
        when(userRepo.lockByAuthProviderId(authProviderId)).thenReturn(Optional.of(user));
        when(user.getId()).thenReturn(userId);
        when(learnerProfileRepo.findByUserId(userId)).thenReturn(Optional.of(profile));
        when(learnerProfileRepo.lockByUserId(userId)).thenReturn(Optional.of(profile));
    }

    @Nested
    class Success {

        @Test
        void readsAnEmptyProfileWithoutWritingInsideAReadOnlyTransaction() {
            when(learnerProfileRepo.findByUserId(userId)).thenReturn(Optional.empty());
            when(learnerProfileRepo.save(any())).thenAnswer(invocation -> invocation.getArgument(0));

            service.currentState();

            verify(learnerProfileRepo, never()).save(any(LearnerProfile.class));
        }

        @Test
        void sendsACertificateLearnerToTheCertificateStep() {
            when(user.aimsAtCertificate()).thenReturn(true);

            service.selectLearningPurposes(new SelectLearningPurposesCommand(Set.of(CERTIFICATE_PURPOSE_ID), null));

            verify(user).selectLearningPurposes(Set.of(LearningPurpose.CERTIFICATE), null);
            verify(user).moveTo(OnboardingStep.CERTIFICATE_TARGET);
        }

        @Test
        void sendsEveryOtherLearnerStraightToTheLevelStep() {
            service.selectLearningPurposes(new SelectLearningPurposesCommand(Set.of(COMMUNICATION_PURPOSE_ID), null));

            verify(user).selectLearningPurposes(Set.of(LearningPurpose.COMMUNICATION), null);
            verify(user).moveTo(OnboardingStep.CURRENT_LEVEL);
        }

        @Test
        void handsTheEntityThePurposeThatComesFirst() {
            service.selectLearningPurposes(new SelectLearningPurposesCommand(Set.of(COMMUNICATION_PURPOSE_ID, 3), 3));

            verify(user).selectLearningPurposes(Set.of(LearningPurpose.COMMUNICATION, LearningPurpose.WORK),
                    LearningPurpose.WORK);
        }

        @Test
        void movesToTheGoalStepOnceALevelIsDeclared() {
            when(user.getLearningPurposes()).thenReturn(Set.of(LearningPurpose.COMMUNICATION));

            service.setCurrentLevel(new SetCurrentLevelCommand(CertificateLevel.B1));

            verify(user).moveTo(OnboardingStep.LEARNING_GOAL);
            // A write locks the profile row, so a test result recorded at the same moment cannot be overwritten.
            verify(learnerProfileRepo).lockByUserId(userId);
        }

        @Test
        void handsTheCompletionRuleTheLevelAndCertificateItMustJudge() {
            when(user.getLearningPurposes()).thenReturn(Set.of(LearningPurpose.CERTIFICATE));
            when(user.aimsAtCertificate()).thenReturn(true);
            profile.declareCurrentLevel(CertificateLevel.B2);
            profile.aimAtCertificate(CertificateType.IELTS);
            profile.setGoal(CertificateType.IELTS, null, new BigDecimal("7"), null, null, 30);

            service.complete();

            verify(user).completeOnboarding(CertificateLevel.B2, true, CertificateType.IELTS);
        }

    }

    @Nested
    class Failure {

        @Test
        void failsWhenTheJwtPointsAtNoUserRow() {
            when(userRepo.findByAuthProviderId(any())).thenReturn(Optional.empty());

            assertThatThrownBy(service::currentState).isInstanceOf(NotFoundException.class)
                    .extracting(e -> ((NotFoundException) e).getCode()).isEqualTo("NOT_FOUND");
        }

        @Test
        void rejectsALearningPurposeThatDoesNotExist() {
            Set<Integer> purposeIds = Set.of(COMMUNICATION_PURPOSE_ID, 404);

            assertThatThrownBy(
                    () -> service.selectLearningPurposes(new SelectLearningPurposesCommand(purposeIds, null)))
                            .isInstanceOf(NotFoundException.class).extracting(e -> ((NotFoundException) e).getCode())
                            .isEqualTo("NOT_FOUND");
            verify(user, never()).selectLearningPurposes(anySet(), any());
        }

        @Test
        void refusesACertificateTargetFromALearnerNotOnThatBranch() {
            when(user.getLearningPurposes()).thenReturn(Set.of(LearningPurpose.COMMUNICATION));

            assertThatThrownBy(
                    () -> service.setCertificateTarget(new SetCertificateTargetCommand(CertificateType.IELTS)))
                            .isInstanceOf(BadRequestException.class)
                            .extracting(e -> ((BadRequestException) e).getCode())
                            .isEqualTo("CERTIFICATE_TARGET_NOT_APPLICABLE");
        }

        @Test
        void reportsThatTheLevelCheckIsNotAvailableWhenANonCertificateLearnerDoesNotKnowTheirLevel() {
            when(user.getLearningPurposes()).thenReturn(Set.of(LearningPurpose.COMMUNICATION));

            assertThatThrownBy(() -> service.setCurrentLevel(new SetCurrentLevelCommand(null)))
                    .isInstanceOf(ConflictException.class).extracting(e -> ((ConflictException) e).getCode())
                    .isEqualTo("LEVEL_CHECK_NOT_AVAILABLE");
        }

        @Test
        void reportsThatThePlacementTestIsNotAvailableWhenACertificateLearnerDoesNotKnowTheirLevel() {
            when(user.getLearningPurposes()).thenReturn(Set.of(LearningPurpose.CERTIFICATE));
            when(user.aimsAtCertificate()).thenReturn(true);

            assertThatThrownBy(() -> service.setCurrentLevel(new SetCurrentLevelCommand(null)))
                    .isInstanceOf(ConflictException.class).extracting(e -> ((ConflictException) e).getCode())
                    .isEqualTo("PLACEMENT_NOT_AVAILABLE");
        }

        @Test
        void refusesTheGoalStepBeforeTheLevelIsKnown() {
            when(user.getLearningPurposes()).thenReturn(Set.of(LearningPurpose.COMMUNICATION));

            assertThatThrownBy(() -> service.setLearningGoal(new SetLearningGoalCommand(null, null, null, null)))
                    .isInstanceOf(ConflictException.class).extracting(e -> ((ConflictException) e).getCode())
                    .isEqualTo("ONBOARDING_LEVEL_REQUIRED");
        }

        @Test
        void rejectsAScoreGoalFromALearnerWithNoCertificateToAimAt() {
            when(user.getLearningPurposes()).thenReturn(Set.of(LearningPurpose.COMMUNICATION));
            profile.declareCurrentLevel(CertificateLevel.B1);

            assertThatThrownBy(() -> service.setLearningGoal(new SetLearningGoalCommand(null, new BigDecimal("5"),
                    new BigDecimal("7.0"), LocalDate.now().plusMonths(6)))).isInstanceOf(BadRequestException.class)
                            .extracting(e -> ((BadRequestException) e).getCode())
                            .isEqualTo("TARGET_SCORE_NOT_APPLICABLE");
        }

        /** The two scores were once saved the wrong way round: a learner at 400 aiming for 800 read back 800 → 400. */
        @Test
        void keepsTheCurrentAndTargetScoresWhereTheLearnerPutThem() {
            when(user.getLearningPurposes()).thenReturn(Set.of(LearningPurpose.CERTIFICATE));
            when(user.aimsAtCertificate()).thenReturn(true);
            profile.declareCurrentLevel(CertificateLevel.B1);

            service.setLearningGoal(new SetLearningGoalCommand(CertificateType.TOEIC, new BigDecimal("400"),
                    new BigDecimal("800"), LocalDate.now().plusMonths(6)));

            assertThat(profile.getCurrentScore()).isEqualByComparingTo("400");
            assertThat(profile.getTargetScore()).isEqualByComparingTo("800");
        }

        /** 00:30 in Ho Chi Minh City is still yesterday in UTC: the study calendar decides what today is. */
        @Test
        void refusesATargetDateThatIsTodayOnTheStudyCalendar() {
            java.time.Clock clock = java.time.Clock.fixed(java.time.Instant.parse("2026-12-09T17:30:00Z"),
                    java.time.ZoneOffset.UTC);
            OnboardingService onboarding = new OnboardingService(userRepo, learnerProfileRepo, currentUser, clock,
                    new StudyCalendar(clock, "Asia/Ho_Chi_Minh"));
            when(user.getLearningPurposes()).thenReturn(Set.of());
            profile.declareCurrentLevel(CertificateLevel.A2);

            assertThatThrownBy(() -> onboarding.setLearningGoal(new SetLearningGoalCommand(null, null, null,
                    LocalDate.parse("2026-12-10"), CertificateLevel.B1, 45))).isInstanceOf(BadRequestException.class)
                            .extracting(e -> ((BadRequestException) e).getCode())
                            .isEqualTo("GOAL_TARGET_DATE_NOT_FUTURE");

            onboarding.setLearningGoal(new SetLearningGoalCommand(null, null, null, LocalDate.parse("2026-12-11"),
                    CertificateLevel.B1, 45));
            assertThat(profile.getTargetDate()).isEqualTo(LocalDate.parse("2026-12-11"));
        }

        @Test
        void refusesALevelTargetFromACertificateLearner() {
            when(user.getLearningPurposes()).thenReturn(Set.of(LearningPurpose.CERTIFICATE));
            when(user.aimsAtCertificate()).thenReturn(true);
            profile.declareCurrentLevel(CertificateLevel.B1);

            assertThatThrownBy(() -> service.setLearningGoal(
                    new SetLearningGoalCommand(CertificateType.IELTS, null, null, null, CertificateLevel.C1, 30)))
                            .isInstanceOf(BadRequestException.class)
                            .extracting(e -> ((BadRequestException) e).getCode())
                            .isEqualTo("TARGET_LEVEL_NOT_APPLICABLE");
        }

        @Test
        void keepsALevelTargetAndStudyTimeFromAnyoneElse() {
            when(user.getLearningPurposes()).thenReturn(Set.of());
            profile.declareCurrentLevel(CertificateLevel.A2);

            service.setLearningGoal(
                    new SetLearningGoalCommand(CertificateType.IELTS, null, null, null, CertificateLevel.B1, 45));

            assertThat(profile.getTargetLevel()).isEqualTo(CertificateLevel.B1);
            assertThat(profile.getDailyStudyMinutes()).isEqualTo(45);
        }

        /** Without a purpose the flow cannot know whether a certificate step belonged in between. */
        @Test
        void refusesTheLevelStepBeforeAPurposeIsChosen() {
            when(user.getLearningPurposes()).thenReturn(Set.of());

            assertThatThrownBy(() -> service.setCurrentLevel(new SetCurrentLevelCommand(CertificateLevel.B1)))
                    .isInstanceOf(ConflictException.class).extracting(e -> ((ConflictException) e).getCode())
                    .isEqualTo("ONBOARDING_PURPOSE_REQUIRED");
        }

        /** An IELTS 45 is a TOEIC habit or a typo, not a goal - and a goal no one can reach misleads every screen. */
        @Test
        void refusesAScoreTheCertificateCannotAward() {
            when(user.getLearningPurposes()).thenReturn(Set.of(LearningPurpose.CERTIFICATE));
            when(user.aimsAtCertificate()).thenReturn(true);
            profile.declareCurrentLevel(CertificateLevel.B1);

            assertThatThrownBy(() -> service.setLearningGoal(new SetLearningGoalCommand(CertificateType.IELTS, null,
                    new BigDecimal("45"), LocalDate.now().plusMonths(6)))).isInstanceOf(BadRequestException.class)
                            .extracting(e -> ((BadRequestException) e).getCode())
                            .isEqualTo("TARGET_SCORE_OUT_OF_RANGE");
            assertThatThrownBy(() -> service.setLearningGoal(new SetLearningGoalCommand(CertificateType.TOEIC,
                    new BigDecimal("7"), new BigDecimal("800"), null))).isInstanceOf(BadRequestException.class)
                            .extracting(e -> ((BadRequestException) e).getCode())
                            .isEqualTo("CURRENT_SCORE_OUT_OF_RANGE");
        }

        @Test
        void refusesATargetNoHigherThanTheScoreAlreadyHeld() {
            when(user.getLearningPurposes()).thenReturn(Set.of(LearningPurpose.CERTIFICATE));
            when(user.aimsAtCertificate()).thenReturn(true);
            profile.declareCurrentLevel(CertificateLevel.B1);

            assertThatThrownBy(() -> service.setLearningGoal(new SetLearningGoalCommand(CertificateType.TOEIC,
                    new BigDecimal("800"), new BigDecimal("800"), LocalDate.now().plusMonths(6))))
                            .isInstanceOf(BadRequestException.class)
                            .extracting(e -> ((BadRequestException) e).getCode())
                            .isEqualTo("TARGET_SCORE_NOT_ABOVE_CURRENT");
            assertThat(profile.getTargetScore()).isNull();
        }

        /** A declared level is not a measured one: the tutor is told which it is, and must not be told wrong. */
        @Test
        void aDeclaredLevelNoLongerClaimsTheEarlierPlacement() {
            when(user.getLearningPurposes()).thenReturn(Set.of(LearningPurpose.COMMUNICATION));
            profile.recordPlacement(CertificateLevel.B1, UUID.randomUUID());

            var state = service.setCurrentLevel(new SetCurrentLevelCommand(CertificateLevel.C1));

            assertThat(profile.getCurrentLevel()).isEqualTo(CertificateLevel.C1);
            assertThat(profile.getPlacementAttemptId()).isNull();
            assertThat(state.placementAttemptId()).isNull();
        }

        /** The home screen stops offering the placement test once the state says one was taken. */
        @Test
        void theStateNamesThePlacementTheLevelCameFrom() {
            UUID attemptId = UUID.randomUUID();
            profile.recordPlacement(CertificateLevel.B1, attemptId);

            var state = service.currentState();

            assertThat(state.currentLevel()).isEqualTo(CertificateLevel.B1);
            assertThat(state.placementAttemptId()).isEqualTo(attemptId);
        }

        @Test
        void acceptsHalfBandsForIeltsAndStepsOfFiveForToeic() {
            assertThat(CertificateType.IELTS.isValidScore(new BigDecimal("6.5"))).isTrue();
            assertThat(CertificateType.IELTS.isValidScore(new BigDecimal("6.3"))).isFalse();
            assertThat(CertificateType.TOEIC.isValidScore(new BigDecimal("785"))).isTrue();
            assertThat(CertificateType.TOEIC.isValidScore(new BigDecimal("787"))).isFalse();
            assertThat(CertificateType.TOEIC.isValidScore(new BigDecimal("995"))).isFalse();
        }

        @Test
        void refusesMissingCertificateGoalOnSaveAndOnCompletion() {
            when(user.getLearningPurposes()).thenReturn(Set.of(LearningPurpose.CERTIFICATE));
            when(user.aimsAtCertificate()).thenReturn(true);
            profile.declareCurrentLevel(CertificateLevel.B1);
            profile.aimAtCertificate(CertificateType.IELTS);
            assertThatThrownBy(
                    () -> service.setLearningGoal(new SetLearningGoalCommand(CertificateType.IELTS, null, null, null)))
                            .isInstanceOf(ConflictException.class).hasMessageContaining("target score");
            assertThatThrownBy(service::complete).isInstanceOf(ConflictException.class)
                    .hasMessageContaining("target score");
            verify(user, never()).completeOnboarding(CertificateLevel.B1, true, CertificateType.IELTS);
        }

        @Test
        void preservesMeasuredScoreWhenTheGoalFormDoesNotResendIt() {
            when(user.getLearningPurposes()).thenReturn(Set.of(LearningPurpose.CERTIFICATE));
            when(user.aimsAtCertificate()).thenReturn(true);
            profile.aimAtCertificate(CertificateType.IELTS);
            profile.recordPlacement(CertificateLevel.B2, UUID.randomUUID(), new BigDecimal("6"));
            service.setLearningGoal(new SetLearningGoalCommand(CertificateType.IELTS, null, new BigDecimal("7"), null));
            assertThat(profile.getCurrentScore()).isEqualByComparingTo("6");
        }

        @Test
        void changingCertificateClearsScoresFromThePreviousScale() {
            profile.aimAtCertificate(CertificateType.IELTS);
            profile.setGoal(CertificateType.IELTS, new BigDecimal("6"), new BigDecimal("7"), null, null, 30);
            profile.aimAtCertificate(CertificateType.TOEIC);
            assertThat(profile.getCurrentScore()).isNull();
            assertThat(profile.getTargetScore()).isNull();
        }

    }

}
