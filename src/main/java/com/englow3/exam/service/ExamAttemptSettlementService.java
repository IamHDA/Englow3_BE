package com.englow3.exam.service;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.stream.Collectors;

import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import com.englow3.exam.api.ExamSittingScored;
import com.englow3.exam.entity.AttemptAnswer;
import com.englow3.exam.entity.AttemptSectionResult;
import com.englow3.exam.entity.CertificateType;
import com.englow3.exam.entity.Exam;
import com.englow3.exam.entity.ExamAttempt;
import com.englow3.exam.entity.ExamAttemptStatus;
import com.englow3.exam.entity.ExamType;
import com.englow3.exam.entity.SectionType;
import com.englow3.exam.helper.IeltsBand;
import com.englow3.exam.query.ExamGradingQuery.GradingQuestion;
import com.englow3.exam.query.ExamGradingQuery;
import com.englow3.exam.repository.AttemptAnswerRepository;
import com.englow3.exam.repository.AttemptSectionResultRepository;
import com.englow3.exam.repository.ExamAttemptRepository;
import com.englow3.exam.repository.ExamRepository;
import com.englow3.grading.api.AnswerGrader;
import com.englow3.shared.error.NotFoundException;
import com.englow3.user.api.PlacementRecorder;

/** Marks from the AI markers, settling a sectioned attempt, and announcing it once it is scored. */
@Service
public class ExamAttemptSettlementService {

    private final ExamAttemptRepository attemptRepo;
    private final AttemptAnswerRepository answerRepo;
    private final AttemptSectionResultRepository sectionResultRepo;
    private final ExamRepository examRepo;
    private final ExamGradingQuery gradingQuery;
    private final AnswerGrader answerGrader;
    private final ApplicationEventPublisher events;
    private final PlacementRecorder placementRecorder;
    private final Clock clock;

    public ExamAttemptSettlementService(ExamAttemptRepository attemptRepo, AttemptAnswerRepository answerRepo,
            AttemptSectionResultRepository sectionResultRepo, ExamRepository examRepo, ExamGradingQuery gradingQuery,
            AnswerGrader answerGrader, ApplicationEventPublisher events, PlacementRecorder placementRecorder,
            Clock clock) {
        this.attemptRepo = attemptRepo;
        this.answerRepo = answerRepo;
        this.sectionResultRepo = sectionResultRepo;
        this.examRepo = examRepo;
        this.gradingQuery = gradingQuery;
        this.answerGrader = answerGrader;
        this.events = events;
        this.placementRecorder = placementRecorder;
        this.clock = clock;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void markAnswer(UUID answerId) {
        answerRepo.findExamAttemptIdById(answerId)
                .ifPresent(attemptId -> takeInMarks(attemptId, answer -> answer.getId().equals(answerId)));
    }

    /**
     * Takes in the finished marks of the chosen answers, then settles the attempt; runs in the caller's transaction.
     */
    public void takeInMarks(UUID attemptId, Predicate<AttemptAnswer> chosen) {
        // ------------- [1]. Lock the attempt and find the answers whose marking has finished -------------
        Optional<ExamAttempt> locked = attemptRepo.findByIdForUpdate(attemptId);
        if (locked.isEmpty()) {
            return;
        }
        ExamAttempt attempt = locked.get();
        List<AttemptAnswer> answers = answerRepo.findByExamAttemptId(attemptId);
        Map<UUID, AnswerGrader.Grading> completed = answerGrader
                .current(answers.stream().filter(chosen).map(AttemptAnswer::getId).toList()).stream()
                .filter(grading -> "COMPLETED".equals(grading.status()))
                .collect(Collectors.toMap(AnswerGrader.Grading::answerId, Function.identity()));
        if (completed.isEmpty()) {
            return;
        }
        // ------------- [2]. Turn each band into the question's points -------------
        Exam exam = requireExam(attempt);
        Map<UUID, GradingQuestion> questions = gradingQuery.load(attempt).stream()
                .collect(Collectors.toMap(GradingQuestion::id, Function.identity()));
        for (AttemptAnswer answer : answers) {
            AnswerGrader.Grading grading = completed.get(answer.getId());
            if (grading != null) {
                answer.mark(IeltsBand.pointsFor(grading.overall(), questions.get(answer.getQuestionId()).maxRawScore()),
                        grading.gradedAt(), grading.revision());
            }
        }
        // ------------- [3]. Re-mark each Writing or Speaking section, then settle the attempt -------------
        List<AttemptSectionResult> sections = sectionResultRepo.findByExamAttemptId(attemptId);
        answers.stream().filter(answer -> questions.get(answer.getQuestionId()).questionType().isProductive())
                .collect(Collectors.groupingBy(answer -> questions.get(answer.getQuestionId()).sectionType()))
                .forEach((sectionType, sectionAnswers) -> markResponses(attempt, exam,
                        requireSection(sections, sectionType), sectionAnswers, questions));
        settleAndAnnounce(attempt, sections, clock.instant());
    }

    /** Marks a Writing or Speaking section once none of its answers still awaits a marker. */
    public void markResponses(ExamAttempt attempt, Exam exam, AttemptSectionResult section, List<AttemptAnswer> answers,
            Map<UUID, GradingQuestion> questions) {
        if (answers.stream().anyMatch(AttemptAnswer::isAwaitingMarks)) {
            return;
        }
        BigDecimal band = exam.getCertificateType() == CertificateType.IELTS && !attempt.isPractice()
                ? IeltsBand.responseBand(section.getSectionType(), answers, questions)
                : null;
        attempt.markSection(section, answers, band);
    }

    /** Settles the attempt and, the first time it is scored, tells other modules and records the band. */
    public void settleAndAnnounce(ExamAttempt attempt, List<AttemptSectionResult> sections, Instant now) {
        settleAndAnnounce(attempt, sections, now, attempt.provisionalBand(sections));
    }

    public void settleAndAnnounce(ExamAttempt attempt, List<AttemptSectionResult> sections, Instant now,
            BigDecimal provisionalBefore) {
        // ------------- [1]. Settle, keeping a record of the band -------------
        boolean wasScored = attempt.getStatus() == ExamAttemptStatus.SCORED;
        BigDecimal overallBefore = attempt.getConvertedScore();
        attempt.settle(sections, now);
        recordIeltsBand(attempt, sections, provisionalBefore, overallBefore);
        // ------------- [2]. First time it is scored: tell other modules, and record a placement result -------------
        if (wasScored || attempt.getStatus() != ExamAttemptStatus.SCORED) {
            return;
        }
        events.publishEvent(new ExamSittingScored(attempt.getId(), attempt.getUserId(), attempt.getExamId(),
                !attempt.isPractice()));
        if (!attempt.isPractice() && requireExam(attempt).getExamType() == ExamType.PLACEMENT) {
            placementRecorder.record(attempt.getUserId(), attempt.getId(), attempt.getScorePercentage(),
                    attempt.getStartedAt());
        }
    }

    private void recordIeltsBand(ExamAttempt attempt, List<AttemptSectionResult> sections, BigDecimal provisionalBefore,
            BigDecimal overallBefore) {
        // ------------- [1]. Only a full sectioned attempt records a band -------------
        if (attempt.isPractice() || !attempt.isSectioned()) {
            return;
        }
        // ------------- [2]. Scored: record the final band when it changed -------------
        BigDecimal overall = attempt.getConvertedScore();
        if (attempt.getStatus() == ExamAttemptStatus.SCORED) {
            if (overall != null && (overallBefore == null || overall.compareTo(overallBefore) != 0)) {
                placementRecorder.recordIeltsBand(attempt.getUserId(), attempt.getId(), IeltsBand.cefr(overall),
                        overall, attempt.getStartedAt(), true);
            }
            return;
        }
        // ------------- [3]. Not yet scored: record the first provisional band -------------
        BigDecimal provisional = attempt.provisionalBand(sections);
        if (provisional != null && provisionalBefore == null) {
            placementRecorder.recordIeltsBand(attempt.getUserId(), attempt.getId(), IeltsBand.cefr(provisional),
                    provisional, attempt.getStartedAt(), false);
        }
    }

    public static AttemptSectionResult requireSection(List<AttemptSectionResult> sections, SectionType sectionType) {
        return sections.stream().filter(section -> section.getSectionType() == sectionType).findFirst()
                .orElseThrow(() -> new NotFoundException("SECTION_NOT_FOUND",
                        "This attempt has no %s section".formatted(sectionType)));
    }

    private Exam requireExam(ExamAttempt attempt) {
        return examRepo.findById(attempt.getExamId()).orElseThrow(
                () -> new NotFoundException("EXAM_NOT_FOUND", "No exam with id %s".formatted(attempt.getExamId())));
    }
}
