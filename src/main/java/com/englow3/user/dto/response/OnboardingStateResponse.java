package com.englow3.user.dto.response;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Set;
import java.util.UUID;

import com.englow3.user.entity.CertificateLevel;
import com.englow3.user.entity.CertificateType;
import com.englow3.user.entity.OnboardingStep;
import com.englow3.user.entity.TargetSkill;
import com.englow3.user.entity.WorkField;
import com.englow3.user.dto.result.OnboardingStateResult;
import io.swagger.v3.oas.annotations.media.Schema;

public record OnboardingStateResponse(OnboardingStep step, Set<Integer> learningPurposeIds,
        @Schema(nullable = true) Integer primaryPurposeId, @Schema(nullable = true) WorkField workField,
        @Schema(nullable = true) String workFieldOther, boolean certificateLearner,
        @Schema(nullable = true) CertificateType targetCertificateType,
        @Schema(nullable = true) CertificateLevel currentLevel, @Schema(nullable = true) BigDecimal targetScore,
        @Schema(nullable = true) LocalDate targetDate, Set<TargetSkill> targetSkills,
        @Schema(nullable = true) CertificateLevel targetLevel, @Schema(nullable = true) Integer dailyStudyMinutes,
        @Schema(nullable = true) UUID placementAttemptId) {

    public static OnboardingStateResponse from(OnboardingStateResult result) {
        return new OnboardingStateResponse(result.step(), result.learningPurposeIds(), result.primaryPurposeId(),
                result.workField(), result.workFieldOther(), result.certificateLearner(),
                result.targetCertificateType(), result.currentLevel(), result.targetScore(), result.targetDate(),
                result.targetSkills(), result.targetLevel(), result.dailyStudyMinutes(), result.placementAttemptId());
    }
}
