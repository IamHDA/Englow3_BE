package com.englow3.user.service;

import java.math.BigDecimal;
import java.util.UUID;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.englow3.user.entity.CertificateLevel;
import com.englow3.user.entity.LearnerProfile;
import com.englow3.user.entity.OnboardingStep;
import com.englow3.user.entity.User;
import com.englow3.user.repository.LearnerProfileRepository;
import com.englow3.user.repository.UserRepository;
import com.englow3.user.api.PlacementRecorder;

import lombok.RequiredArgsConstructor;
import com.englow3.user.entity.CertificateType;
import java.time.Instant;

@Service
@RequiredArgsConstructor
public class PlacementRecorderImpl implements PlacementRecorder {

    private final UserRepository userRepo;
    private final LearnerProfileRepository learnerProfileRepo;

    private static final CefrBand[] BANDS = { new CefrBand(new BigDecimal("90"), CertificateLevel.C2),
            new CefrBand(new BigDecimal("75"), CertificateLevel.C1),
            new CefrBand(new BigDecimal("60"), CertificateLevel.B2),
            new CefrBand(new BigDecimal("45"), CertificateLevel.B1),
            new CefrBand(new BigDecimal("25"), CertificateLevel.A2) };

    private static final CertificateLevel LOWEST_LEVEL = CertificateLevel.A1;

    private record CefrBand(BigDecimal minPercentage, CertificateLevel level) {
    }

    @Transactional
    public void record(UUID userId, UUID attemptId, BigDecimal scorePercentage, Instant measuredAt) {
        // ------------- [1]. Lock the user and their profile -------------
        User user = userRepo.lockById(userId).orElse(null);
        if (user == null) {
            return;
        }

        LearnerProfile profile = learnerProfileRepo.lockByUserId(userId)
                .orElseGet(() -> learnerProfileRepo.save(LearnerProfile.forUser(userId)));

        // ------------- [2]. Ignore a measurement older than the one stored -------------
        if (!profile.acceptMeasurement(attemptId, measuredAt, true))
            return;
        profile.recordPlacement(levelFor(scorePercentage), attemptId);

        // ------------- [3]. A measured level completes the level step -------------
        if (user.getOnboardingStep() == OnboardingStep.CURRENT_LEVEL) {
            user.moveTo(OnboardingStep.LEARNING_GOAL);
        }
    }

    @Override
    @Transactional
    public void recordLevelCheck(UUID userId, UUID examAttemptId, String level, Instant measuredAt) {
        // ------------- [1]. Lock the user and the learner profile; a deleted user is skipped -------------
        CertificateLevel measured = CertificateLevel.valueOf(level);
        User user = userRepo.lockById(userId).orElse(null);
        if (user == null) {
            return;
        }
        LearnerProfile profile = learnerProfileRepo.lockByUserId(userId)
                .orElseGet(() -> learnerProfileRepo.save(LearnerProfile.forUser(userId)));
        // ------------- [2]. Record the level unless a newer measurement is already there -------------
        if (!profile.acceptMeasurement(examAttemptId, measuredAt, true))
            return;
        profile.recordLevelCheck(measured, examAttemptId);
        // ------------- [3]. Move onboarding past the current-level step -------------
        if (user.getOnboardingStep() == OnboardingStep.CURRENT_LEVEL) {
            user.moveTo(OnboardingStep.LEARNING_GOAL);
        }
    }

    @Override
    @Transactional
    public void recordIeltsBand(UUID userId, UUID examAttemptId, String level, BigDecimal band, Instant measuredAt,
            boolean finalResult) {
        // ------------- [1]. Lock the user and their profile -------------
        CertificateLevel measured = CertificateLevel.valueOf(level);
        User user = userRepo.lockById(userId).orElse(null);
        if (user == null) {
            return;
        }
        LearnerProfile profile = learnerProfileRepo.lockByUserId(userId)
                .orElseGet(() -> learnerProfileRepo.save(LearnerProfile.forUser(userId)));
        // ------------- [2]. Only an IELTS learner takes a newer band -------------
        if (profile.getTargetCertificateType() != CertificateType.IELTS
                || !profile.acceptMeasurement(examAttemptId, measuredAt, finalResult))
            return;
        profile.recordPlacement(measured, examAttemptId, band);
        // ------------- [3]. A measured level completes the level step -------------
        if (user.getOnboardingStep() == OnboardingStep.CURRENT_LEVEL) {
            user.moveTo(OnboardingStep.LEARNING_GOAL);
        }
    }

    public static CertificateLevel levelFor(BigDecimal scorePercentage) {
        if (scorePercentage == null) {
            return LOWEST_LEVEL;
        }
        for (CefrBand band : BANDS) {
            if (scorePercentage.compareTo(band.minPercentage()) >= 0) {
                return band.level();
            }
        }
        return LOWEST_LEVEL;
    }
}
