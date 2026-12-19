package com.englow3.exam.service;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.englow3.exam.api.ScoredExamAttemptReader;
import com.englow3.exam.entity.Exam;
import com.englow3.exam.entity.ExamAttempt;
import com.englow3.exam.entity.ExamAttemptMode;
import com.englow3.exam.entity.ExamAttemptStatus;
import com.englow3.exam.entity.ExamType;
import com.englow3.exam.query.SectionScoreQuery;
import com.englow3.exam.repository.ExamAttemptRepository;
import com.englow3.exam.repository.ExamRepository;

import lombok.RequiredArgsConstructor;

@Service
@RequiredArgsConstructor
public class ScoredExamAttemptReaderImpl implements ScoredExamAttemptReader {
    private final ExamAttemptRepository attemptRepo;
    private final ExamRepository examRepo;
    private final SectionScoreQuery sectionScores;

    @Override
    @Transactional(readOnly = true)
    public Optional<Sitting> read(UUID attemptId, UUID ownerId) {
        return attemptRepo.findById(attemptId).filter(attempt -> attempt.getUserId().equals(ownerId))
                .flatMap(attempt -> examRepo.findById(attempt.getExamId()).map(exam -> sitting(attempt, exam)));
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<Sitting> latestFullSitting(UUID examId, UUID ownerId, Instant since) {
        return attemptRepo
                .findFirstByUserIdAndExamIdAndModeAndStatusAndStartedAtGreaterThanEqualOrderByStartedAtDesc(ownerId,
                        examId, ExamAttemptMode.FULL, ExamAttemptStatus.SCORED, since)
                .flatMap(attempt -> examRepo.findById(examId).map(exam -> sitting(attempt, exam)));
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<Sitting> latestFull(UUID ownerId, String examType) {
        return attemptRepo.findLatestFullOfType(ownerId, ExamType.valueOf(examType))
                .flatMap(attempt -> examRepo.findById(attempt.getExamId()).map(exam -> sitting(attempt, exam)));
    }

    @Override
    @Transactional(readOnly = true)
    public List<UUID> examIdsOfFullSittings(UUID ownerId, String examType) {
        return attemptRepo.findFullExamIdsOfType(ownerId, ExamType.valueOf(examType));
    }

    @Override
    @Transactional(readOnly = true)
    public List<SittingRef> scoredFullSince(String examType, Instant since, int page, int size) {
        return attemptRepo.findScoredFullSince(ExamType.valueOf(examType), since, PageRequest.of(page, size)).stream()
                .map(row -> new SittingRef((UUID) row[0], (UUID) row[1])).toList();
    }

    private Sitting sitting(ExamAttempt attempt, Exam exam) {
        boolean scored = attempt.getStatus() == ExamAttemptStatus.SCORED;
        return new Sitting(attempt.getId(), exam.getId(), exam.getExamType().name(),
                exam.getCertificateType() == null ? null : exam.getCertificateType().name(),
                exam.getCertificateVariant() == null ? null : exam.getCertificateVariant().name(), scored,
                attempt.getMode() == ExamAttemptMode.FULL, scored ? attempt.getScorePercentage() : null,
                scored ? attempt.getConvertedScore() : null, attempt.getScoredAt(),
                scored || attempt.isSectioned() ? sectionScores.sections(attempt.getId(), exam.getId()) : List.of(),
                attempt.getStartedAt(), attempt.getStatus().name());
    }
}
