package com.englow3.exam.service.impl;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.englow3.exam.dto.command.SubmitExamAttemptCommand;
import com.englow3.exam.dto.result.ExamAttemptResult;
import com.englow3.exam.entity.AttemptSectionResult;
import com.englow3.exam.entity.AttemptSectionStatus;
import com.englow3.exam.entity.Exam;
import com.englow3.exam.entity.ExamAttempt;
import com.englow3.exam.entity.ExamSection;
import com.englow3.exam.entity.SectionType;
import com.englow3.exam.helper.SubmissionGrader;
import com.englow3.exam.query.ExamGradingQuery;
import com.englow3.exam.query.ExamGradingQuery.GradingQuestion;
import com.englow3.exam.repository.AttemptAnswerOptionRepository;
import com.englow3.exam.repository.AttemptAnswerRepository;
import com.englow3.exam.repository.AttemptSectionResultRepository;
import com.englow3.exam.repository.ExamAttemptRepository;
import com.englow3.exam.repository.ExamRepository;
import com.englow3.exam.repository.ExamSectionRepository;
import com.englow3.exam.service.ExamAttemptSectionService;
import com.englow3.shared.error.ConflictException;
import com.englow3.shared.error.NotFoundException;
import com.englow3.user.api.UserDirectory;

/**
 * Every write takes the attempt's row lock, so two requests on one attempt cannot both see the sections as they were;
 * {@code @Version} on the attempt catches a writer that skipped it.
 */
@Service
public class ExamAttemptSectionServiceImpl implements ExamAttemptSectionService {

    private final ExamAttemptRepository attemptRepo;
    private final AttemptSectionResultRepository sectionResultRepo;
    private final ExamRepository examRepo;
    private final ExamSectionRepository examSectionRepo;
    private final ExamGradingQuery gradingQuery;
    private final AttemptAnswerRepository answerRepo;
    private final AttemptAnswerOptionRepository answerOptionRepo;
    private final UserDirectory userDirectory;
    private final Clock clock;

    public ExamAttemptSectionServiceImpl(ExamAttemptRepository attemptRepo,
            AttemptSectionResultRepository sectionResultRepo, ExamRepository examRepo,
            ExamSectionRepository examSectionRepo, ExamGradingQuery gradingQuery, AttemptAnswerRepository answerRepo,
            AttemptAnswerOptionRepository answerOptionRepo, UserDirectory userDirectory, Clock clock) {
        this.attemptRepo = attemptRepo;
        this.sectionResultRepo = sectionResultRepo;
        this.examRepo = examRepo;
        this.examSectionRepo = examSectionRepo;
        this.gradingQuery = gradingQuery;
        this.answerRepo = answerRepo;
        this.answerOptionRepo = answerOptionRepo;
        this.userDirectory = userDirectory;
        this.clock = clock;
    }

    @Transactional
    public ExamAttemptResult openSection(UUID attemptId, SectionType sectionType) {
        ExamAttempt attempt = requireOwnedAttempt(attemptId);
        List<AttemptSectionResult> sections = sectionResultRepo.findByExamAttemptId(attemptId);
        AttemptSectionResult section = requireSection(sections, sectionType);
        questionsMarkedByKey(attempt, sectionType);
        Exam exam = requireExam(attempt);
        int limitSeconds = examSectionRepo.findFirstByExamIdAndSectionTypeOrderByOrderNo(exam.getId(), sectionType)
                .map(ExamSection::getTimeLimitSeconds).orElse(exam.getDurationSeconds());
        attempt.openSection(section, limitSeconds, clock.instant());
        return ExamAttemptResult.sectioned(attempt, false, sections);
    }

    @Transactional
    public ExamAttemptResult submitSection(SubmitExamAttemptCommand command, SectionType sectionType) {
        ExamAttempt attempt = requireOwnedAttempt(command.attemptId());
        List<AttemptSectionResult> sections = sectionResultRepo.findByExamAttemptId(attempt.getId());
        AttemptSectionResult section = requireSection(sections, sectionType);
        Instant now = clock.instant();
        if (section.getStatus() == AttemptSectionStatus.IN_PROGRESS && !now.isBefore(section.getExpiresAt())) {
            throw new ConflictException("SECTION_TIME_UP", "The time for this section has run out");
        }
        Map<UUID, GradingQuestion> questions = questionsMarkedByKey(attempt, sectionType).stream()
                .collect(Collectors.toMap(GradingQuestion::id, Function.identity()));
        SubmissionGrader.validate(command.answers(), questions);
        SubmissionGrader.Graded graded = SubmissionGrader.grade(attempt.getId(), command.answers(), questions, now);

        attempt.submitSection(section, graded.rawScore(), graded.correctCount(), now);
        answerRepo.saveAll(graded.answers());
        answerOptionRepo.saveAll(graded.options());
        attempt.settle(sections, now);
        return ExamAttemptResult.sectioned(attempt, false, sections);
    }

    @Transactional
    public ExamAttemptResult skipSection(UUID attemptId, SectionType sectionType) {
        ExamAttempt attempt = requireOwnedAttempt(attemptId);
        List<AttemptSectionResult> sections = sectionResultRepo.findByExamAttemptId(attemptId);
        AttemptSectionResult section = requireSection(sections, sectionType);
        attempt.skipSection(section, requireExam(attempt).getExamType());
        attempt.settle(sections, clock.instant());
        return ExamAttemptResult.sectioned(attempt, false, sections);
    }

    /**
     * Written and spoken responses are marked by criteria, which arrives later; until then such a section cannot be
     * sat.
     */
    private List<GradingQuestion> questionsMarkedByKey(ExamAttempt attempt, SectionType sectionType) {
        List<GradingQuestion> questions = gradingQuery.load(attempt.getExamId()).stream()
                .filter(question -> question.sectionType() == sectionType).toList();
        if (questions.stream().anyMatch(question -> question.questionType().isProductive())) {
            throw new ConflictException("SECTION_NEEDS_GRADING",
                    "The %s section holds written or spoken responses, which are marked by criteria and cannot be sat yet"
                            .formatted(sectionType));
        }
        return questions;
    }

    private ExamAttempt requireOwnedAttempt(UUID attemptId) {
        UUID userId = userDirectory.requireCurrentUserId();
        return attemptRepo.findByIdForUpdate(attemptId).filter(attempt -> attempt.getUserId().equals(userId))
                .orElseThrow(() -> new NotFoundException("EXAM_ATTEMPT_NOT_FOUND",
                        "No exam attempt with id %s".formatted(attemptId)));
    }

    private static AttemptSectionResult requireSection(List<AttemptSectionResult> sections, SectionType sectionType) {
        return sections.stream().filter(section -> section.getSectionType() == sectionType).findFirst()
                .orElseThrow(() -> new NotFoundException("ATTEMPT_SECTION_NOT_FOUND",
                        "This attempt has no %s section".formatted(sectionType)));
    }

    private Exam requireExam(ExamAttempt attempt) {
        return examRepo.findById(attempt.getExamId()).orElseThrow(
                () -> new NotFoundException("EXAM_NOT_FOUND", "No exam with id %s".formatted(attempt.getExamId())));
    }
}
