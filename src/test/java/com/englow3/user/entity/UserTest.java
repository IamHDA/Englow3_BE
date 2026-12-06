package com.englow3.user.entity;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.Set;

import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import com.englow3.shared.error.BadRequestException;
import com.englow3.shared.error.ConflictException;

class UserTest {
    @Nested
    class Success {

        @Test
        void completesWhenPurposeAndLevelArePresent() {
            User user = new User();
            user.selectLearningPurposes(Set.of(LearningPurpose.CERTIFICATE, LearningPurpose.COMMUNICATION),
                    LearningPurpose.CERTIFICATE, null, null);

            user.completeOnboarding(CertificateLevel.B2, true, CertificateType.IELTS);

            assertThat(user.getOnboardingStep()).isEqualTo(OnboardingStep.COMPLETED);
        }

        /** Editing a goal after onboarding is an edit, not a trip back through the flow and its popup. */
        @Test
        void staysCompletedWhenAStepIsAnsweredAgain() {
            User user = new User();
            user.selectLearningPurposes(Set.of(LearningPurpose.COMMUNICATION), null, null, null);
            user.completeOnboarding(CertificateLevel.B2, false, null);

            user.moveTo(OnboardingStep.LEARNING_GOAL);

            assertThat(user.getOnboardingStep()).isEqualTo(OnboardingStep.COMPLETED);
        }

        @Test
        void replacesTheWholeLearningPurposeSelectionOnEachCall() {
            User user = new User();
            user.selectLearningPurposes(Set.of(LearningPurpose.CERTIFICATE, LearningPurpose.COMMUNICATION),
                    LearningPurpose.CERTIFICATE, null, null);

            user.selectLearningPurposes(Set.of(LearningPurpose.WORK), null, WorkField.IT, null);

            assertThat(user.getLearningPurposes()).containsExactly(LearningPurpose.WORK);
        }

        @Test
        void aimsAtACertificateOnlyWhileThatPurposeIsSelected() {
            User user = new User();
            user.selectLearningPurposes(Set.of(LearningPurpose.CERTIFICATE, LearningPurpose.TRAVEL),
                    LearningPurpose.CERTIFICATE, null, null);
            assertThat(user.aimsAtCertificate()).isTrue();

            user.selectLearningPurposes(Set.of(LearningPurpose.TRAVEL), null, null, null);

            assertThat(user.aimsAtCertificate()).isFalse();
        }

        @Test
        void aSinglePurposeComesFirstWithoutBeingNamed() {
            User user = new User();
            user.selectLearningPurposes(Set.of(LearningPurpose.TRAVEL), null, null, null);

            assertThat(user.primaryLearningPurpose()).contains(LearningPurpose.TRAVEL);
        }

        @Test
        void keepsTheWorkFieldOnTheWorkPurposeAndTheLearnersOwnWordsForOther() {
            User user = new User();
            user.selectLearningPurposes(Set.of(LearningPurpose.WORK, LearningPurpose.TRAVEL), LearningPurpose.TRAVEL,
                    WorkField.OTHER, "  Logistics  ");

            assertThat(user.primaryLearningPurpose()).contains(LearningPurpose.TRAVEL);
            assertThat(user.workField()).isEqualTo(WorkField.OTHER);
            assertThat(user.workFieldOther()).isEqualTo("Logistics");
            assertThat(user.getPurposeChoices()).filteredOn(c -> c.purpose() == LearningPurpose.TRAVEL)
                    .allSatisfy(c -> assertThat(c.workField()).isNull());
        }

        @Test
        void acceptsAnEmptyTargetSkillSelectionAsDontKnow() {
            User user = new User();
            user.selectTargetSkills(Set.of(TargetSkill.READING));

            user.selectTargetSkills(Set.of());

            assertThat(user.getTargetSkills()).isEmpty();
        }

    }

    @Nested
    class Failure {

        @Test
        void refusesToCompleteWithoutAnyLearningPurpose() {
            User user = new User();

            assertThatThrownBy(() -> user.completeOnboarding(CertificateLevel.B1, false, null))
                    .isInstanceOf(ConflictException.class).extracting(e -> ((ConflictException) e).getCode())
                    .isEqualTo("ONBOARDING_PURPOSE_REQUIRED");
            assertThat(user.getOnboardingStep()).isNotEqualTo(OnboardingStep.COMPLETED);
        }

        @Test
        void refusesToCompleteWithoutAKnownLevel() {
            User user = new User();
            user.selectLearningPurposes(Set.of(LearningPurpose.COMMUNICATION), null, null, null);

            assertThatThrownBy(() -> user.completeOnboarding(null, false, null)).isInstanceOf(ConflictException.class)
                    .extracting(e -> ((ConflictException) e).getCode()).isEqualTo("ONBOARDING_LEVEL_REQUIRED");
            assertThat(user.getOnboardingStep()).isNotEqualTo(OnboardingStep.COMPLETED);
        }

        @Test
        void refusesToCompleteWhenACertificateLearnerPickedNoCertificate() {
            User user = new User();
            user.selectLearningPurposes(Set.of(LearningPurpose.COMMUNICATION), null, null, null);

            assertThatThrownBy(() -> user.completeOnboarding(CertificateLevel.B1, true, null))
                    .isInstanceOf(ConflictException.class).extracting(e -> ((ConflictException) e).getCode())
                    .isEqualTo("ONBOARDING_CERTIFICATE_TARGET_REQUIRED");
            assertThat(user.getOnboardingStep()).isNotEqualTo(OnboardingStep.COMPLETED);
        }

        @Test
        void wantsToKnowWhichOfSeveralPurposesComesFirst() {
            User user = new User();
            Set<LearningPurpose> two = Set.of(LearningPurpose.COMMUNICATION, LearningPurpose.TRAVEL);

            assertThatThrownBy(() -> user.selectLearningPurposes(two, null, null, null))
                    .isInstanceOf(BadRequestException.class)
                    .hasFieldOrPropertyWithValue("code", "PRIMARY_PURPOSE_REQUIRED");
            assertThatThrownBy(() -> user.selectLearningPurposes(two, LearningPurpose.WORK, null, null))
                    .isInstanceOf(BadRequestException.class)
                    .hasFieldOrPropertyWithValue("code", "PRIMARY_PURPOSE_NOT_SELECTED");
        }

        @Test
        void wantsAWorkFieldWithTheWorkPurposeOnly() {
            User user = new User();

            assertThatThrownBy(() -> user.selectLearningPurposes(Set.of(LearningPurpose.WORK), null, null, null))
                    .isInstanceOf(BadRequestException.class).hasFieldOrPropertyWithValue("code", "WORK_FIELD_REQUIRED");
            assertThatThrownBy(
                    () -> user.selectLearningPurposes(Set.of(LearningPurpose.TRAVEL), null, WorkField.IT, null))
                            .isInstanceOf(BadRequestException.class)
                            .hasFieldOrPropertyWithValue("code", "WORK_FIELD_NOT_APPLICABLE");
            assertThatThrownBy(
                    () -> user.selectLearningPurposes(Set.of(LearningPurpose.WORK), null, WorkField.OTHER, " "))
                            .isInstanceOf(BadRequestException.class)
                            .hasFieldOrPropertyWithValue("code", "WORK_FIELD_OTHER_REQUIRED");
            assertThatThrownBy(
                    () -> user.selectLearningPurposes(Set.of(LearningPurpose.WORK), null, WorkField.IT, "Logistics"))
                            .isInstanceOf(BadRequestException.class)
                            .hasFieldOrPropertyWithValue("code", "WORK_FIELD_OTHER_NOT_APPLICABLE");
        }

        @Test
        void rejectsAnEmptyLearningPurposeSelection() {
            User user = new User();

            assertThatThrownBy(() -> user.selectLearningPurposes(Set.of(), null, null, null))
                    .isInstanceOf(ConflictException.class).extracting(e -> ((ConflictException) e).getCode())
                    .isEqualTo("ONBOARDING_PURPOSE_REQUIRED");
        }

    }

}
