package com.englow3.user.dto.result;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.stream.Collectors;

import com.englow3.user.entity.CertificateLevel;
import com.englow3.user.entity.CertificateType;
import com.englow3.user.entity.LearnerProfile;
import com.englow3.user.entity.LearningPurpose;
import com.englow3.user.entity.OnboardingStep;
import com.englow3.user.entity.TargetSkill;
import com.englow3.user.entity.User;
import com.englow3.user.entity.WorkField;

/**
 * @param primaryPurposeId
 *            the purpose that comes first; null before any is chosen
 * @param placementAttemptId
 *            the placement attempt the current level was measured by; null when the learner chose the level themselves
 *            or has not taken the test
 */
public record OnboardingStateResult(OnboardingStep step, Set<Integer> learningPurposeIds, Integer primaryPurposeId,
        WorkField workField, String workFieldOther, boolean certificateLearner, CertificateType targetCertificateType,
        CertificateLevel currentLevel, BigDecimal targetScore, LocalDate targetDate, Set<TargetSkill> targetSkills,
        CertificateLevel targetLevel, Integer dailyStudyMinutes, UUID placementAttemptId) {

    public static OnboardingStateResult of(User user, LearnerProfile profile, boolean certificateLearner) {
        return new OnboardingStateResult(user.getOnboardingStep(),
                user.getLearningPurposes().stream().map(LearningPurpose::getId)
                        .collect(Collectors.toCollection(TreeSet::new)),
                user.primaryLearningPurpose().map(LearningPurpose::getId).orElse(null), user.workField(),
                user.workFieldOther(), certificateLearner, profile.getTargetCertificateType(),
                profile.getCurrentLevel(), profile.getTargetScore(), profile.getTargetDate(),
                new TreeSet<>(user.getTargetSkills()), profile.getTargetLevel(), profile.getDailyStudyMinutes(),
                profile.getPlacementAttemptId());
    }
}
