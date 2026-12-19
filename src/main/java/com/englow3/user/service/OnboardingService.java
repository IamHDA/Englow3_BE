package com.englow3.user.service;

import java.math.BigDecimal;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.englow3.shared.error.BadRequestException;
import com.englow3.shared.error.ConflictException;
import com.englow3.shared.error.NotFoundException;
import com.englow3.shared.security.CurrentUser;
import com.englow3.shared.time.StudyCalendar;
import com.englow3.user.dto.command.SelectLearningPurposesCommand;
import com.englow3.user.dto.command.SelectTargetSkillsCommand;
import com.englow3.user.dto.command.SetCertificateTargetCommand;
import com.englow3.user.dto.command.SetCurrentLevelCommand;
import com.englow3.user.dto.command.SetLearningGoalCommand;
import com.englow3.user.dto.result.LearningPurposeResult;
import com.englow3.user.dto.result.OnboardingStateResult;
import com.englow3.user.entity.CertificateType;
import com.englow3.user.entity.CertificateLevel;
import com.englow3.user.entity.LearnerProfile;
import com.englow3.user.entity.LearningPurpose;
import com.englow3.user.entity.OnboardingStep;
import com.englow3.user.entity.User;
import com.englow3.user.repository.LearnerProfileRepository;
import com.englow3.user.repository.UserRepository;

import lombok.RequiredArgsConstructor;
import java.time.Clock;

@Service
@RequiredArgsConstructor
public class OnboardingService {

    private final UserRepository userRepo;
    private final LearnerProfileRepository learnerProfileRepo;
    private final CurrentUser currentUser;
    private final Clock clock;
    private final StudyCalendar calendar;

    @Transactional(readOnly = true)
    public OnboardingStateResult currentState() {
        User user = requireCurrentUser();
        return state(user,
                learnerProfileRepo.findByUserId(user.getId()).orElseGet(() -> LearnerProfile.forUser(user.getId())));
    }

    @Transactional(readOnly = true)
    public List<LearningPurposeResult> listLearningPurposes() {
        return Arrays.stream(LearningPurpose.values()).map(LearningPurposeResult::from).toList();
    }

    @Transactional
    public OnboardingStateResult selectLearningPurposes(SelectLearningPurposesCommand command) {
        // ------------- [1]. Resolve the chosen purposes -------------
        User user = lockCurrentUser();
        Set<LearningPurpose> purposes = EnumSet.noneOf(LearningPurpose.class);
        for (Integer id : command.purposeIds()) {
            purposes.add(LearningPurpose.fromId(id)
                    .orElseThrow(() -> new NotFoundException("One or more learning purposes do not exist")));
        }

        LearningPurpose primary = command.primaryPurposeId() == null ? null
                : LearningPurpose.fromId(command.primaryPurposeId())
                        .orElseThrow(() -> new NotFoundException("One or more learning purposes do not exist"));
        // ------------- [2]. Save them and move to the next step -------------
        user.selectLearningPurposes(purposes, primary);
        user.moveTo(isCertificateLearner(user) ? OnboardingStep.CERTIFICATE_TARGET : OnboardingStep.CURRENT_LEVEL);

        return state(user, profileOf(user));
    }

    @Transactional
    public OnboardingStateResult setCertificateTarget(SetCertificateTargetCommand command) {
        User user = lockCurrentUser();
        if (!isCertificateLearner(user)) {
            throw new BadRequestException("CERTIFICATE_TARGET_NOT_APPLICABLE",
                    "Only a learner with the certificate purpose picks a certificate to aim for");
        }

        LearnerProfile profile = profileOf(user);
        profile.aimAtCertificate(command.certificateType());
        user.moveTo(OnboardingStep.CURRENT_LEVEL);

        return state(user, profile);
    }

    @Transactional
    public OnboardingStateResult setCurrentLevel(SetCurrentLevelCommand command) {
        // ------------- [1]. The level step needs a level and a purpose -------------
        User user = lockCurrentUser();
        if (command.level() == null) {
            throw levelAssessmentUnavailable(isCertificateLearner(user));
        }
        if (user.getLearningPurposes().isEmpty()) {
            throw new ConflictException("ONBOARDING_PURPOSE_REQUIRED",
                    "The level step opens only once a learning purpose is chosen");
        }

        // ------------- [2]. Record the level and move on -------------
        LearnerProfile profile = profileOf(user);
        profile.declareCurrentLevel(command.level(), clock.instant());
        user.moveTo(OnboardingStep.LEARNING_GOAL);

        return state(user, profile);
    }

    @Transactional
    public OnboardingStateResult setLearningGoal(SetLearningGoalCommand command) {
        // ------------- [1]. The goal step needs a known level -------------
        User user = lockCurrentUser();
        LearnerProfile profile = profileOf(user);
        boolean certificateLearner = isCertificateLearner(user);
        if (profile.getCurrentLevel() == null) {
            throw new ConflictException("ONBOARDING_LEVEL_REQUIRED",
                    "The goal step opens only once the level is known");
        }
        // ------------- [2]. Score goals are for certificate learners, level goals for the rest -------------
        if (command.targetScore() != null && !certificateLearner) {
            throw new BadRequestException("TARGET_SCORE_NOT_APPLICABLE",
                    "Only a certificate learner has a score to aim at");
        }

        if (command.targetLevel() != null && certificateLearner) {
            throw new BadRequestException("TARGET_LEVEL_NOT_APPLICABLE",
                    "A certificate learner aims at a score, not at a level");
        }
        if (certificateLearner && command.certificateType() == null) {
            throw new BadRequestException("ONBOARDING_CERTIFICATE_TARGET_REQUIRED", "Choose a certificate first");
        }
        // ------------- [3]. Scores must be on the scale and the target above the current score -------------
        requireGoal(certificateLearner, profile.getCurrentLevel(), command.targetScore(), command.targetLevel());
        BigDecimal currentScore = command.currentScore() != null ? command.currentScore()
                : profile.getTargetCertificateType() == command.certificateType() ? profile.getCurrentScore() : null;
        requireScoreOnScale(command.certificateType(), currentScore, "CURRENT_SCORE_OUT_OF_RANGE");
        requireScoreOnScale(command.certificateType(), command.targetScore(), "TARGET_SCORE_OUT_OF_RANGE");
        if (currentScore != null && command.targetScore() != null
                && command.targetScore().compareTo(currentScore) <= 0) {
            throw new BadRequestException("TARGET_SCORE_NOT_ABOVE_CURRENT",
                    "The target score must be higher than the current score");
        }
        // The study calendar's day, not the server's: a learner near midnight would otherwise be judged on another day.
        if (command.targetDate() != null && !command.targetDate().isAfter(calendar.today())) {
            throw new BadRequestException("GOAL_TARGET_DATE_NOT_FUTURE", "The target date must be in the future");
        }

        // ------------- [4]. Save the goal and move on -------------
        profile.setGoal(certificateLearner ? command.certificateType() : null, certificateLearner ? currentScore : null,
                command.targetScore(), command.targetDate(), command.targetLevel(), command.dailyStudyMinutes());
        user.moveTo(OnboardingStep.TARGET_SKILLS);

        return state(user, profile);
    }

    @Transactional
    public OnboardingStateResult selectTargetSkills(SelectTargetSkillsCommand command) {
        User user = lockCurrentUser();
        user.selectTargetSkills(command.skills() == null ? Set.of() : command.skills());
        return state(user, profileOf(user));
    }

    @Transactional
    public OnboardingStateResult complete() {
        User user = lockCurrentUser();
        LearnerProfile profile = profileOf(user);

        boolean certificateLearner = isCertificateLearner(user);
        requireGoal(certificateLearner, profile.getCurrentLevel(), profile.getTargetScore(), profile.getTargetLevel());
        user.completeOnboarding(profile.getCurrentLevel(), certificateLearner, profile.getTargetCertificateType());

        return state(user, profile);
    }

    private static void requireScoreOnScale(CertificateType certificate, BigDecimal score, String code) {
        if (score != null && (certificate == null || !certificate.isValidScore(score))) {
            if (certificate == null) {
                throw new BadRequestException(code, "A certificate is required for a score");
            }
            throw new BadRequestException(code, "%s is not a %s score; %s scores run %s"
                    .formatted(score.toPlainString(), certificate, certificate, certificate.scoreRange()));
        }
    }

    private static void requireGoal(boolean certificateLearner, CertificateLevel currentLevel, BigDecimal score,
            CertificateLevel targetLevel) {
        if (certificateLearner && score == null) {
            throw new ConflictException("ONBOARDING_TARGET_SCORE_REQUIRED", "Choose a target score to plan towards");
        }
        if (!certificateLearner && currentLevel != null && currentLevel != CertificateLevel.C2 && targetLevel == null) {
            throw new ConflictException("ONBOARDING_TARGET_LEVEL_REQUIRED", "Choose a target level to plan towards");
        }
    }

    private User requireCurrentUser() {
        return CurrentUserLookup.require(userRepo, currentUser);
    }

    private User lockCurrentUser() {
        UUID authProviderId = currentUser.authProviderId();
        return userRepo.lockByAuthProviderId(authProviderId).orElseThrow(UserNotFound::forSignIn);
    }

    private LearnerProfile profileOf(User user) {
        return learnerProfileRepo.lockByUserId(user.getId())
                .orElseGet(() -> learnerProfileRepo.save(LearnerProfile.forUser(user.getId())));
    }

    private boolean isCertificateLearner(User user) {
        return user.aimsAtCertificate();
    }

    private ConflictException levelAssessmentUnavailable(boolean certificateLearner) {
        return certificateLearner
                ? new ConflictException("PLACEMENT_NOT_AVAILABLE",
                        "Declare a level here, or take the placement test to have it set from the result")
                : new ConflictException("LEVEL_CHECK_NOT_AVAILABLE",
                        "Declare a level here, or take the level check to have it set from the result");
    }

    private OnboardingStateResult state(User user, LearnerProfile profile) {
        return OnboardingStateResult.of(user, profile, isCertificateLearner(user));
    }
}
