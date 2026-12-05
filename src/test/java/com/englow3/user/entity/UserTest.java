package com.englow3.user.entity;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.Set;

import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import com.englow3.shared.error.ConflictException;

class UserTest {
    @Nested
    class Success {

        @Test
        void completesWhenPurposeAndLevelArePresent() {
            User user = new User();
            user.selectLearningPurposes(Set.of(LearningPurpose.CERTIFICATE, LearningPurpose.COMMUNICATION));

            user.completeOnboarding(CertificateLevel.B2, true, CertificateType.IELTS);

            assertThat(user.getOnboardingStep()).isEqualTo(OnboardingStep.COMPLETED);
        }

        /** Editing a goal after onboarding is an edit, not a trip back through the flow and its popup. */
        @Test
        void staysCompletedWhenAStepIsAnsweredAgain() {
            User user = new User();
            user.selectLearningPurposes(Set.of(LearningPurpose.COMMUNICATION));
            user.completeOnboarding(CertificateLevel.B2, false, null);

            user.moveTo(OnboardingStep.LEARNING_GOAL);

            assertThat(user.getOnboardingStep()).isEqualTo(OnboardingStep.COMPLETED);
        }

        @Test
        void replacesTheWholeLearningPurposeSelectionOnEachCall() {
            User user = new User();
            user.selectLearningPurposes(Set.of(LearningPurpose.CERTIFICATE, LearningPurpose.COMMUNICATION));

            user.selectLearningPurposes(Set.of(LearningPurpose.WORK));

            assertThat(user.getLearningPurposes()).containsExactly(LearningPurpose.WORK);
        }

        @Test
        void aimsAtACertificateOnlyWhileThatPurposeIsSelected() {
            User user = new User();
            user.selectLearningPurposes(Set.of(LearningPurpose.CERTIFICATE, LearningPurpose.TRAVEL));
            assertThat(user.aimsAtCertificate()).isTrue();

            user.selectLearningPurposes(Set.of(LearningPurpose.TRAVEL));

            assertThat(user.aimsAtCertificate()).isFalse();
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
            user.selectLearningPurposes(Set.of(LearningPurpose.COMMUNICATION));

            assertThatThrownBy(() -> user.completeOnboarding(null, false, null)).isInstanceOf(ConflictException.class)
                    .extracting(e -> ((ConflictException) e).getCode()).isEqualTo("ONBOARDING_LEVEL_REQUIRED");
            assertThat(user.getOnboardingStep()).isNotEqualTo(OnboardingStep.COMPLETED);
        }

        @Test
        void refusesToCompleteWhenACertificateLearnerPickedNoCertificate() {
            User user = new User();
            user.selectLearningPurposes(Set.of(LearningPurpose.COMMUNICATION));

            assertThatThrownBy(() -> user.completeOnboarding(CertificateLevel.B1, true, null))
                    .isInstanceOf(ConflictException.class).extracting(e -> ((ConflictException) e).getCode())
                    .isEqualTo("ONBOARDING_CERTIFICATE_TARGET_REQUIRED");
            assertThat(user.getOnboardingStep()).isNotEqualTo(OnboardingStep.COMPLETED);
        }

        @Test
        void rejectsAnEmptyLearningPurposeSelection() {
            User user = new User();

            assertThatThrownBy(() -> user.selectLearningPurposes(Set.of())).isInstanceOf(ConflictException.class)
                    .extracting(e -> ((ConflictException) e).getCode()).isEqualTo("ONBOARDING_PURPOSE_REQUIRED");
        }

    }

}
