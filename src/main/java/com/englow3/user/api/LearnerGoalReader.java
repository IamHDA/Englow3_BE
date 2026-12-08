package com.englow3.user.api;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface LearnerGoalReader {

    Optional<Goal> read(UUID userId);

    record Goal(UUID userId, String currentLevel, boolean certificateLearner, String targetCertificate,
            BigDecimal currentScore, BigDecimal targetScore, String targetLevel, LocalDate targetDate,
            Integer dailyStudyMinutes, List<String> purposeCodes, String primaryPurpose, List<String> targetSkills) {
    }
}
