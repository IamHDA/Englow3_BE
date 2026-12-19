package com.englow3.exam.service;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import com.englow3.exam.dto.command.StartExamAttemptCommand.OpenAttempt;
import com.englow3.exam.dto.command.StartExamAttemptCommand;
import com.englow3.exam.dto.projection.LearnerExamPaperProjection.Part;
import com.englow3.exam.dto.result.ExamAttemptResult;
import com.englow3.exam.entity.AttemptSectionResult;
import com.englow3.exam.entity.Exam;
import com.englow3.exam.entity.ExamAttempt;
import com.englow3.exam.entity.ExamAttemptMode;
import com.englow3.exam.entity.ExamAttemptStatus;
import com.englow3.exam.entity.ExamStatus;
import com.englow3.exam.entity.ExamType;
import com.englow3.exam.entity.SectionType;
import com.englow3.exam.query.ExamGradingQuery.GradingQuestion;
import com.englow3.exam.query.ExamGradingQuery;
import com.englow3.exam.query.ExamOutlineQuery;
import com.englow3.exam.repository.AttemptSectionResultRepository;
import com.englow3.exam.repository.ExamAttemptRepository;
import com.englow3.exam.repository.ExamRepository;
import com.englow3.shared.error.BadRequestException;
import com.englow3.shared.error.ConflictException;
import com.englow3.shared.error.NotFoundException;
import com.englow3.user.api.UserDirectory;

/** Starting, resuming or replacing a learner's exam attempt, and the list of past attempts. */
@Service
public class ExamAttemptService {

    private static final Logger log = LoggerFactory.getLogger(ExamAttemptService.class);

    static final int MAX_PRACTICE_MINUTES = 300;

    private final ExamRepository examRepo;
    private final ExamAttemptRepository attemptRepo;
    private final AttemptSectionResultRepository sectionResultRepo;
    private final ExamGradingQuery gradingQuery;
    private final ExamOutlineQuery outlineQuery;
    private final UserDirectory userDirectory;
    private final ExamAttemptScoringService scoring;
    private final ExamSectionSweepService sweep;
    private final TransactionTemplate transactions;
    private final Clock clock;
    private final Duration fullAttemptGrace;
    private final Duration submissionWindow;

    public ExamAttemptService(ExamRepository examRepo, ExamAttemptRepository attemptRepo,
            AttemptSectionResultRepository sectionResultRepo, ExamGradingQuery gradingQuery,
            ExamOutlineQuery outlineQuery, UserDirectory userDirectory, ExamAttemptScoringService scoring,
            ExamSectionSweepService sweep, TransactionTemplate transactions, Clock clock,
            @Value("${app.exam.full-attempt-grace}") Duration fullAttemptGrace,
            @Value("${app.exam.submission-window}") Duration submissionWindow) {
        this.examRepo = examRepo;
        this.attemptRepo = attemptRepo;
        this.sectionResultRepo = sectionResultRepo;
        this.gradingQuery = gradingQuery;
        this.outlineQuery = outlineQuery;
        this.userDirectory = userDirectory;
        this.scoring = scoring;
        this.sweep = sweep;
        this.transactions = transactions;
        this.clock = clock;
        this.fullAttemptGrace = fullAttemptGrace;
        this.submissionWindow = submissionWindow;
    }

    @Transactional(readOnly = true)
    public Page<ExamAttemptResult> attemptHistory(Pageable pageable) {
        UUID userId = userDirectory.requireCurrentUserId();
        Page<ExamAttempt> page = attemptRepo.findByUserIdOrderByStartedAtDesc(userId, pageable);
        Map<UUID, String> titles = page.getContent().isEmpty() ? Map.of()
                : examRepo.findAllById(page.getContent().stream().map(ExamAttempt::getExamId).toList()).stream()
                        .collect(Collectors.toMap(Exam::getId, Exam::getTitle));
        Map<UUID, ExamOutlineQuery.OutlinePart> parts = outlineQuery.describe(page.getContent().stream()
                .flatMap(attempt -> attempt.getPartIds().stream()).collect(Collectors.toSet()));
        return page
                .map(attempt -> ExamAttemptResult.summary(attempt, titles.get(attempt.getExamId())).withParts(parts));
    }

    public ExamAttemptResult start(UUID examId) {
        return start(StartExamAttemptCommand.full(examId));
    }

    @Transactional(readOnly = true)
    public Optional<ExamAttemptResult> activeAttempt(UUID examId, ExamAttemptMode mode) {
        requirePublishedExam(examId);
        return attemptRepo
                .findFirstByUserIdAndExamIdAndModeAndStatusOrderByStartedAtDesc(userDirectory.requireCurrentUserId(),
                        examId, mode, ExamAttemptStatus.IN_PROGRESS)
                .filter(attempt -> clock.instant().isBefore(attempt.getExpiresAt()))
                .filter(attempt -> !attempt.isAbandoned(clock.instant(), fullAttemptGrace))
                .map(attempt -> startedResult(attempt, true));
    }

    /** Starts, resumes or replaces an attempt; an expired sectioned one has its overdue sections handed in first. */
    public ExamAttemptResult start(StartExamAttemptCommand command) {
        handInExpiredSections(command);
        return transactions.execute(status -> startOrResume(command));
    }

    /** The sweep seals recordings in object storage, so it runs before the start's transaction, as of now. */
    private void handInExpiredSections(StartExamAttemptCommand command) {
        Instant now = clock.instant();
        attemptRepo
                .findFirstByUserIdAndExamIdAndModeAndStatusOrderByStartedAtDesc(userDirectory.requireCurrentUserId(),
                        command.examId(), command.mode(), ExamAttemptStatus.IN_PROGRESS)
                .filter(open -> open.isSectioned() && !now.isBefore(open.getExpiresAt())).ifPresent(expired -> {
                    try {
                        sweep.sweep(expired.getId(), now);
                    } catch (RuntimeException failure) {
                        // closeExpired then finds it still open and refuses the start with ATTEMPT_STILL_CLOSING.
                        log.warn("Expired exam attempt {} not swept before a new start: {}", expired.getId(),
                                failure.toString());
                    }
                });
    }

    private ExamAttemptResult startOrResume(StartExamAttemptCommand command) {
        // ------------- [1]. The exam, and which parts a practice covers -------------
        Exam exam = requirePublishedExam(command.examId());
        UUID userId = userDirectory.requireCurrentUserId();
        Instant now = clock.instant();
        PracticePlan practice = command.mode() == ExamAttemptMode.PRACTICE ? planPractice(exam, command) : null;

        // ------------- [2]. An attempt already open: resume it, replace it, or refuse -------------
        ExamAttempt open = liveAttempt(userId, exam.getId(), command.mode(), now).orElse(null);
        if (open != null && now.isBefore(open.getExpiresAt())) {
            boolean sameShape = practice == null
                    ? open.matches(ExamAttemptMode.FULL, Set.of(), exam.getDurationSeconds())
                    : open.matches(ExamAttemptMode.PRACTICE, practice.partIds(), practice.timeLimitSeconds());
            if (command.onOpen() == OpenAttempt.RESUME || (sameShape && command.onOpen() != OpenAttempt.REPLACE)) {
                return startedResult(open, true);
            }
            if (command.onOpen() != OpenAttempt.REPLACE) {
                throw new ConflictException("ATTEMPT_IN_PROGRESS", open.isPractice()
                        ? "A practice of this exam is still open; resume it or finish it before starting another"
                        : "A full attempt at this exam is still open; resume it or finish it before starting another");
            }
            setAside(open, now);
        } else if (open != null) {
            closeExpired(open, now);
        }

        // ------------- [3]. Nothing left to resume -------------
        if (command.onOpen() == OpenAttempt.RESUME) {
            throw new ConflictException("ATTEMPT_NO_LONGER_ACTIVE", "This attempt is no longer available to resume");
        }

        // ------------- [4]. Start the new attempt; a sectioned one gets a row per section up front -------------
        ExamAttempt saved = attemptRepo.save(newAttempt(exam, userId, practice, now));
        if (saved.isSectioned()) {
            sectionResultRepo.saveAll(notStartedSections(saved));
        }
        return startedResult(saved, false);
    }

    /** The learner's in-progress attempt in this mode; one left abandoned past its grace period is closed first. */
    private Optional<ExamAttempt> liveAttempt(UUID userId, UUID examId, ExamAttemptMode mode, Instant now) {
        var active = attemptRepo.findFirstByUserIdAndExamIdAndModeAndStatusOrderByStartedAtDesc(userId, examId, mode,
                ExamAttemptStatus.IN_PROGRESS);
        if (active.isPresent() && active.get().isAbandoned(now, fullAttemptGrace)) {
            scoring.finalizeAbandonedLocked(active.get().getId(), now);
            attemptRepo.flush();
            return Optional.empty();
        }
        return active;
    }

    /** REPLACE: a sectioned open attempt is set aside, a flat one is scored on the answers it has so far. */
    private void setAside(ExamAttempt open, Instant now) {
        ExamAttempt locked = attemptRepo.findByIdForUpdate(open.getId()).orElseThrow();
        if (locked.isSectioned()) {
            locked.setAside(sectionResultRepo.findByExamAttemptId(locked.getId()));
        } else if (locked.getStatus() == ExamAttemptStatus.IN_PROGRESS) {
            scoring.scoreAttempt(locked, scoring.storedAnswers(locked.getId()), now);
        }
        attemptRepo.flush();
    }

    /** An attempt whose time ran out unsubmitted: a sectioned one is settled, a flat one scored as of its expiry. */
    private void closeExpired(ExamAttempt expired, Instant now) {
        ExamAttempt locked = attemptRepo.findByIdForUpdate(expired.getId()).orElseThrow();
        if (locked.isSectioned()) {
            locked.settle(sectionResultRepo.findByExamAttemptId(locked.getId()), now);
        } else if (locked.getStatus() == ExamAttemptStatus.IN_PROGRESS) {
            scoring.scoreAttempt(locked, scoring.storedAnswers(locked.getId()), locked.getExpiresAt());
        }
        // A section the sweep could not hand in keeps the attempt open; a second one would break the unique index.
        if (locked.getStatus() == ExamAttemptStatus.IN_PROGRESS) {
            throw new ConflictException("ATTEMPT_STILL_CLOSING",
                    "The last attempt at this exam is still being handed in; try again in a minute");
        }
        attemptRepo.flush();
    }

    private ExamAttempt newAttempt(Exam exam, UUID userId, PracticePlan practice, Instant now) {
        // ------------- [1]. A full sitting is worth what its questions add up to -------------
        if (practice == null) {
            int questionCount = Math.toIntExact(examRepo.countQuestions(exam.getId()));
            BigDecimal questionsWorth = examRepo.sumQuestionScores(exam.getId());
            // An exam whose questions carry no scores yet falls back to the exam's own maximum.
            BigDecimal maxRawScore = questionsWorth != null && questionsWorth.signum() > 0 ? questionsWorth
                    : exam.getMaxRawScore();
            // A Writing or Speaking answer is graded after it is handed in, so such a paper is sat section by section.
            Duration window = examRepo.countProductiveSections(exam.getId()) > 0 ? submissionWindow : null;
            return ExamAttempt.start(exam, userId, questionCount, maxRawScore, window, now);
        }
        // ------------- [2]. A practice sitting of the chosen parts, sectioned or not -------------
        return practice.sectioned()
                ? ExamAttempt.startSectionedPractice(exam, userId, practice.partIds(), practice.questionCount(),
                        practice.maxRawScore(), practice.timeLimitSeconds(), now)
                : ExamAttempt.startPractice(exam, userId, practice.partIds(), practice.questionCount(),
                        practice.maxRawScore(), practice.timeLimitSeconds(), now);
    }

    private List<AttemptSectionResult> notStartedSections(ExamAttempt attempt) {
        return gradingQuery.load(attempt).stream()
                .collect(Collectors.groupingBy(GradingQuestion::sectionType, LinkedHashMap::new, Collectors.toList()))
                .entrySet().stream().map(
                        section -> AttemptSectionResult.notStarted(
                                attempt.getId(), section.getKey(), section.getValue().stream()
                                        .map(GradingQuestion::maxRawScore).reduce(BigDecimal.ZERO, BigDecimal::add),
                                section.getValue().size()))
                .toList();
    }

    private ExamAttemptResult startedResult(ExamAttempt attempt, boolean resumed) {
        if (attempt.isSectioned()) {
            return scoring.named(ExamAttemptResult.sectioned(attempt, resumed,
                    sectionResultRepo.findByExamAttemptId(attempt.getId())));
        }
        return scoring.named(ExamAttemptResult.started(attempt, resumed));
    }

    private record PracticePlan(Set<UUID> partIds, int questionCount, BigDecimal maxRawScore, Integer timeLimitSeconds,
            boolean sectioned) {
    }

    private PracticePlan planPractice(Exam exam, StartExamAttemptCommand command) {
        // ------------- [1]. Placement and level tests are only taken in full -------------
        if (exam.getExamType() == ExamType.PLACEMENT || exam.getExamType() == ExamType.LEVEL_CHECK) {
            throw new BadRequestException("PRACTICE_NOT_AVAILABLE",
                    "A placement or level test can only be taken in full - it decides the learner's level");
        }
        // ------------- [2]. At least one part, and a time limit within bounds -------------
        if (command.partIds() == null || command.partIds().isEmpty()) {
            throw new BadRequestException("PRACTICE_PARTS_REQUIRED", "Choose at least one part to practise");
        }
        Integer minutes = command.timeLimitMinutes();
        if (minutes != null && (minutes < 1 || minutes > MAX_PRACTICE_MINUTES)) {
            throw new BadRequestException("PRACTICE_TIME_LIMIT_INVALID",
                    "A practice time limit is between 1 and %d minutes".formatted(MAX_PRACTICE_MINUTES));
        }
        // ------------- [3]. Every part from this exam; add up questions and points -------------
        Map<UUID, ExamOutlineQuery.OutlinePart> parts = outlineQuery.load(exam.getId()).stream()
                .collect(Collectors.toMap(ExamOutlineQuery.OutlinePart::id, Function.identity()));
        long questions = 0;
        BigDecimal maxRawScore = BigDecimal.ZERO;
        boolean sectioned = false;
        for (UUID partId : command.partIds()) {
            ExamOutlineQuery.OutlinePart part = parts.get(partId);
            if (part == null) {
                throw new BadRequestException("PART_NOT_IN_EXAM",
                        "Part %s does not belong to this exam".formatted(partId));
            }
            sectioned |= part.sectionType() == SectionType.WRITING || part.sectionType() == SectionType.SPEAKING;
            questions += part.questionCount();
            maxRawScore = maxRawScore.add(part.maxRawScore());
        }
        // ------------- [4]. The chosen parts must hold questions -------------
        if (questions == 0) {
            throw new BadRequestException("PRACTICE_HAS_NO_QUESTIONS", "The chosen parts hold no questions");
        }
        return new PracticePlan(Set.copyOf(command.partIds()), Math.toIntExact(questions), maxRawScore,
                minutes == null ? null : minutes * 60, sectioned);
    }

    private Exam requirePublishedExam(UUID examId) {
        return examRepo.findById(examId).filter(exam -> exam.getStatus() == ExamStatus.PUBLISHED)
                .orElseThrow(() -> examNotFound(examId));
    }

    private static NotFoundException examNotFound(UUID examId) {
        return new NotFoundException("No published exam with id %s".formatted(examId));
    }
}
