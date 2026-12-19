package com.englow3.exam.entity;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

import com.englow3.exam.helper.IeltsBand;
import com.englow3.shared.error.ConflictException;

import jakarta.persistence.CollectionTable;
import jakarta.persistence.Column;
import jakarta.persistence.ElementCollection;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.Table;
import lombok.Getter;
import java.math.RoundingMode;

@Entity
@Table(name = "exam_attempts")
@Getter
public class ExamAttempt {

    @Id
    private UUID id;

    @Column(name = "exam_id", nullable = false, updatable = false)
    private UUID examId;

    @Column(name = "user_id", nullable = false, updatable = false)
    private UUID userId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private ExamAttemptStatus status;

    @Column(name = "started_at", nullable = false, updatable = false)
    private Instant startedAt;

    @Column(name = "expires_at", nullable = false, updatable = false)
    private Instant expiresAt;

    // Handed in section by section, each on its own clock, until expiresAt; set when its parts hold Writing or
    // Speaking.
    @Column(nullable = false, updatable = false)
    private boolean sectioned;

    @Column(name = "submitted_at")
    private Instant submittedAt;

    @Column(name = "scored_at")
    private Instant scoredAt;

    @Column(name = "raw_score")
    private BigDecimal rawScore;

    @Column(name = "max_raw_score", nullable = false, updatable = false)
    private BigDecimal maxRawScore;

    @Column(name = "converted_score")
    private BigDecimal convertedScore;

    @Column(name = "last_seen_at")
    private Instant lastSeenAt;

    @Column(name = "score_percentage")
    private BigDecimal scorePercentage;

    @Column(name = "correct_answer_count")
    private Integer correctAnswerCount;

    @Column(name = "question_count", nullable = false, updatable = false)
    private int questionCount;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, updatable = false)
    private ExamAttemptMode mode;

    @Column(name = "time_limit_seconds", updatable = false)
    private Integer timeLimitSeconds;

    @ElementCollection(fetch = FetchType.EAGER)
    @CollectionTable(name = "exam_attempt_parts", joinColumns = @JoinColumn(name = "exam_attempt_id"))
    @Column(name = "section_part_id", nullable = false)
    private Set<UUID> partIds = new HashSet<>();

    public static final Duration UNTIMED_PRACTICE_WINDOW = Duration.ofHours(24);

    /** When marks are expected by, counted from the deadline; shown to the learner, it closes nothing. */
    public static final Duration GRADING_WINDOW = Duration.ofDays(7);

    // A final hand-in sent as the clock runs out reaches us a moment late over the network; it still counts.
    public static final Duration HAND_IN_GRACE = Duration.ofSeconds(10);

    protected ExamAttempt() {
    }

    public static ExamAttempt start(Exam exam, UUID userId, int questionCount, Instant now) {
        return start(exam, userId, questionCount, exam.getMaxRawScore(), null, now);
    }

    /** A null submission window is one sitting on the paper's clock; otherwise sections are handed in within it. */
    public static ExamAttempt start(Exam exam, UUID userId, int questionCount, BigDecimal maxRawScore,
            Duration submissionWindow, Instant now) {
        // ------------- [1]. A full attempt timed by the paper's duration -------------
        ExamAttempt attempt = new ExamAttempt();
        attempt.id = UUID.randomUUID();
        attempt.examId = exam.getId();
        attempt.userId = userId;
        attempt.status = ExamAttemptStatus.IN_PROGRESS;
        attempt.startedAt = now;
        attempt.expiresAt = now.plusSeconds(exam.getDurationSeconds());
        attempt.maxRawScore = maxRawScore;
        attempt.questionCount = questionCount;
        attempt.mode = ExamAttemptMode.FULL;
        attempt.timeLimitSeconds = exam.getDurationSeconds();
        attempt.lastSeenAt = now;
        // ------------- [2]. A sectioned sitting ends at its submission window instead -------------
        if (submissionWindow != null) {
            attempt.sectioned = true;
            attempt.expiresAt = now.plus(submissionWindow);
        }
        return attempt;
    }

    public static ExamAttempt startPractice(Exam exam, UUID userId, Collection<UUID> partIds, int questionCount,
            BigDecimal maxRawScore, Integer timeLimitSeconds, Instant now) {
        // ------------- [1]. A practice covers at least one part -------------
        if (partIds.isEmpty()) {
            throw new IllegalArgumentException("A practice covers at least one part");
        }
        // ------------- [2]. Timed by its own limit, or open for the untimed-practice window -------------
        ExamAttempt attempt = new ExamAttempt();
        attempt.id = UUID.randomUUID();
        attempt.examId = exam.getId();
        attempt.userId = userId;
        attempt.status = ExamAttemptStatus.IN_PROGRESS;
        attempt.startedAt = now;
        attempt.expiresAt = timeLimitSeconds == null ? now.plus(UNTIMED_PRACTICE_WINDOW)
                : now.plusSeconds(timeLimitSeconds);
        attempt.maxRawScore = maxRawScore;
        attempt.questionCount = questionCount;
        attempt.mode = ExamAttemptMode.PRACTICE;
        attempt.timeLimitSeconds = timeLimitSeconds;
        attempt.partIds = new HashSet<>(partIds);
        return attempt;
    }

    public static ExamAttempt startSectionedPractice(Exam exam, UUID userId, Collection<UUID> partIds,
            int questionCount, BigDecimal maxRawScore, Integer timeLimitSeconds, Instant now) {
        ExamAttempt attempt = startPractice(exam, userId, partIds, questionCount, maxRawScore, timeLimitSeconds, now);
        attempt.sectioned = true;
        return attempt;
    }

    public void touch(Instant now) {
        if (status == ExamAttemptStatus.IN_PROGRESS && (lastSeenAt == null || now.isAfter(lastSeenAt))) {
            lastSeenAt = now;
        }
    }

    public Instant lastSeen() {
        return lastSeenAt != null ? lastSeenAt : startedAt;
    }

    public boolean isAbandoned(Instant now, Duration grace) {
        return mode == ExamAttemptMode.FULL && !isSectioned() && status == ExamAttemptStatus.IN_PROGRESS
                && !now.isBefore(lastSeen().plus(grace));
    }

    /** Answers are taken while the attempt is open and its clock has not run out. */
    public boolean isAcceptingAnswers(Instant now) {
        return status == ExamAttemptStatus.IN_PROGRESS && now.isBefore(expiresAt);
    }

    public void requireAcceptingAnswers(Instant now) {
        if (!isAcceptingAnswers(now)) {
            throw new ConflictException("ATTEMPT_EXPIRED", "Answers can only be saved before the deadline");
        }
    }

    public boolean isScored() {
        return status == ExamAttemptStatus.SCORED;
    }

    /** A whole hand-in is taken only while the attempt is open; a scored or closed one is final. */
    public void requireNotFinalized() {
        if (status != ExamAttemptStatus.IN_PROGRESS) {
            throw new ConflictException("ATTEMPT_ALREADY_FINALIZED", "This exam attempt has already been finalized");
        }
    }

    public void requireNotAbandoned(Instant now, Duration grace) {
        if (isAbandoned(now, grace)) {
            throw new ConflictException("ATTEMPT_EXPIRED", "This sitting ended when it was left");
        }
    }

    public boolean isPractice() {
        return mode == ExamAttemptMode.PRACTICE;
    }

    public boolean isSectioned() {
        return sectioned;
    }

    /** The time by which a sectioned attempt must have every section in; null for a single sitting. */
    public Instant deadline() {
        return sectioned ? expiresAt : null;
    }

    public boolean matches(ExamAttemptMode requestedMode, Set<UUID> requestedParts, Integer requestedLimitSeconds) {
        if (mode != requestedMode) {
            return false;
        }
        if (mode == ExamAttemptMode.FULL) {
            return true;
        }
        return partIds.equals(requestedParts) && Objects.equals(timeLimitSeconds, requestedLimitSeconds);
    }

    public void score(BigDecimal rawScore, int correctAnswerCount, Instant now) {
        if (status != ExamAttemptStatus.IN_PROGRESS && status != ExamAttemptStatus.AWAITING_GRADES) {
            throw new ConflictException("ATTEMPT_ALREADY_FINALIZED", "This exam attempt has already been finalized");
        }
        total(rawScore, correctAnswerCount);
        if (submittedAt == null) {
            this.submittedAt = now;
        }
        this.scoredAt = now;
        this.status = ExamAttemptStatus.SCORED;
    }

    private void total(BigDecimal rawScore, int correctAnswerCount) {
        this.rawScore = rawScore;
        this.scorePercentage = maxRawScore.signum() == 0 ? BigDecimal.ZERO
                : rawScore.multiply(BigDecimal.valueOf(100)).divide(maxRawScore, 2, RoundingMode.HALF_UP)
                        .min(BigDecimal.valueOf(100));
        this.correctAnswerCount = correctAnswerCount;
    }

    public void recordConvertedScore(BigDecimal score) {
        if (status != ExamAttemptStatus.SCORED || isPractice())
            throw new ConflictException("ATTEMPT_CONVERSION_NOT_AVAILABLE",
                    "Only a scored full sitting can receive a converted score");
        if (convertedScore != null && convertedScore.compareTo(score) != 0)
            throw new ConflictException("ATTEMPT_ALREADY_CONVERTED", "A recorded conversion is immutable");
        convertedScore = Objects.requireNonNull(score);
    }

    /** Whether a whole (unsectioned) hand-in sent now comes too late, even with the grace. */
    public boolean isPastHandIn(Instant now) {
        return !now.isBefore(expiresAt.plus(HAND_IN_GRACE));
    }

    public void expire(Instant now) {
        if (status == ExamAttemptStatus.IN_PROGRESS && !now.isBefore(expiresAt)) {
            status = ExamAttemptStatus.EXPIRED;
        }
    }

    public void openSection(AttemptSectionResult section, int limitSeconds, Instant now) {
        requireBeforeDeadline(now);
        Instant clockEnd = isPractice() ? expiresAt : now.plusSeconds(limitSeconds);
        section.open(now, expiresAt.isBefore(clockEnd) ? expiresAt : clockEnd);
    }

    /**
     * A full sitting runs as IELTS does: one clock at a time, the written skills in paper order back to back, and
     * Speaking before them all or after them all, never between.
     */
    public void requireTurn(AttemptSectionResult section, List<AttemptSectionResult> inPaperOrder, Instant now) {
        // ------------- [1]. A closed attempt says so before any turn; a practice picks its own order -------------
        requireBeforeDeadline(now);
        if (isPractice() || !isSectioned()) {
            return;
        }
        // ------------- [2]. One clock at a time -------------
        if (inPaperOrder.stream()
                .anyMatch(other -> other.getSectionType() != section.getSectionType() && other.isRunning(now))) {
            throw new ConflictException("SECTION_OUT_OF_ORDER", "Another section is still running; hand it in first");
        }
        // ------------- [3]. Speaking goes before or after the written skills -------------
        List<AttemptSectionResult> written = inPaperOrder.stream()
                .filter(other -> other.getSectionType() != SectionType.SPEAKING).toList();
        if (section.getSectionType() == SectionType.SPEAKING) {
            boolean begun = written.stream().anyMatch(other -> other.getStatus() != AttemptSectionStatus.NOT_STARTED);
            if (begun && !written.stream().allMatch(other -> other.isOver(now))) {
                throw new ConflictException("SECTION_OUT_OF_ORDER",
                        "Speaking comes before the written skills or after them, not between");
            }
            return;
        }
        // ------------- [4]. A written skill waits for the ones before it on the paper -------------
        for (AttemptSectionResult earlier : written) {
            if (earlier.getSectionType() == section.getSectionType()) {
                return;
            }
            if (!earlier.isOver(now)) {
                throw new ConflictException("SECTION_OUT_OF_ORDER",
                        "%s comes first".formatted(earlier.getSectionType()));
            }
        }
    }

    public void submitSection(AttemptSectionResult section, Instant now) {
        requireInProgress();
        section.submit(now);
    }

    public void submitSection(AttemptSectionResult section, BigDecimal rawScore, int correctAnswerCount,
            BigDecimal band, Instant now) {
        submitSection(section, now);
        section.recordScore(rawScore, correctAnswerCount, band);
    }

    public void scoreSection(AttemptSectionResult section, Collection<AttemptAnswer> answers, BigDecimal band) {
        if (answers.stream().anyMatch(AttemptAnswer::isAwaitingGrade)) {
            throw new ConflictException("SECTION_GRADES_PENDING", "A section is scored once every answer is graded");
        }
        BigDecimal rawScore = answers.stream().map(AttemptAnswer::getAwardedRawScore).reduce(BigDecimal.ZERO,
                BigDecimal::add);
        int correctAnswerCount = (int) answers.stream().filter(AttemptAnswer::isCorrect).count();
        section.recordScore(rawScore, correctAnswerCount, band);
    }

    public void requireSectionOpen(AttemptSectionResult section, Instant now) {
        requireInProgress();
        section.requireOpen(now);
    }

    /** A hand-in is taken a moment past the section's clock; drafts and uploads are not. */
    public void requireHandInOpen(AttemptSectionResult section, Instant now) {
        requireInProgress();
        section.requireHandInOpen(now);
    }

    public void requireSectionEditable(AttemptSectionResult section, Instant now) {
        requireInProgress();
        if (section.isOverdue(now)) {
            throw new ConflictException("SECTION_EXPIRED", "The time for this section has run out");
        }
        section.requireOpen(now);
    }

    public void expireSection(AttemptSectionResult section, Instant now) {
        requireInProgress();
        section.expire(now);
    }

    public void skipSection(AttemptSectionResult section, ExamType examType, Instant now) {
        requireBeforeDeadline(now);
        if (examType != ExamType.LEVEL_CHECK || section.getSectionType() != SectionType.SPEAKING) {
            throw new ConflictException("SECTION_NOT_SKIPPABLE",
                    "Only the Speaking section of a level check can be skipped");
        }
        section.skip();
    }

    public void setAside(Collection<AttemptSectionResult> sections) {
        if (!isPractice()) {
            throw new ConflictException("ATTEMPT_NOT_REPLACEABLE",
                    "An attempt with a submission window is handed in section by section; it cannot be replaced");
        }
        if (status != ExamAttemptStatus.IN_PROGRESS) {
            return;
        }
        sections.forEach(AttemptSectionResult::closeUnfinished);
        status = ExamAttemptStatus.EXPIRED;
    }

    public boolean allRequiredSectionsIn(Collection<AttemptSectionResult> sections) {
        return !sections.isEmpty() && sections.stream().allMatch(AttemptSectionResult::isComplete);
    }

    public void settle(Collection<AttemptSectionResult> sections, Instant now) {
        // ------------- [1]. Only a sectioned attempt settles -------------
        if (!isSectioned()) {
            return;
        }
        // ------------- [2]. Already scored: refresh the totals and the band -------------
        if (status == ExamAttemptStatus.SCORED) {
            total(rawScoreOf(sections), correctAnswerCountOf(sections));
            convertedScore = overallBand(sections);
            return;
        }
        // ------------- [3]. Only an open attempt moves on -------------
        if (status != ExamAttemptStatus.IN_PROGRESS && status != ExamAttemptStatus.AWAITING_GRADES) {
            return;
        }
        // ------------- [4]. A section is missing: expire once the deadline has passed and no draft waits -------------
        if (!allRequiredSectionsIn(sections)) {
            // A section still open past its clock waits for the sweep to hand in its draft before the attempt closes.
            if (!now.isBefore(expiresAt) && sections.stream().noneMatch(section -> section.isOverdue(now))) {
                status = ExamAttemptStatus.EXPIRED;
            }
            return;
        }
        // ------------- [5]. Every section is in: stamp the hand-in time -------------
        if (submittedAt == null) {
            submittedAt = sections.stream().map(AttemptSectionResult::getSubmittedAt).filter(Objects::nonNull)
                    .max(Comparator.naturalOrder()).orElse(now);
        }
        // ------------- [6]. Everything is handed in: wait for the grades, however long they take -------------
        if (sections.stream().anyMatch(AttemptSectionResult::isAwaitingGrade)) {
            status = ExamAttemptStatus.AWAITING_GRADES;
            return;
        }
        // ------------- [7]. Score it -------------
        score(rawScoreOf(sections), correctAnswerCountOf(sections), now);
        convertedScore = overallBand(sections);
    }

    private static BigDecimal rawScoreOf(Collection<AttemptSectionResult> sections) {
        return sections.stream().map(AttemptSectionResult::getRawScore).filter(Objects::nonNull).reduce(BigDecimal.ZERO,
                BigDecimal::add);
    }

    private static int correctAnswerCountOf(Collection<AttemptSectionResult> sections) {
        return sections.stream().map(AttemptSectionResult::getCorrectAnswerCount).filter(Objects::nonNull)
                .mapToInt(Integer::intValue).sum();
    }

    private BigDecimal overallBand(Collection<AttemptSectionResult> sections) {
        if (isPractice() || sections.size() < SectionType.values().length
                || sections.stream().anyMatch(section -> section.getConvertedScore() == null)) {
            return null;
        }
        return IeltsBand.mean(sections.stream().map(AttemptSectionResult::getConvertedScore).toList());
    }

    public BigDecimal provisionalBand(Collection<AttemptSectionResult> sections) {
        if (isPractice() || sections.size() < SectionType.values().length) {
            return null;
        }
        BigDecimal listening = bandOf(sections, SectionType.LISTENING);
        BigDecimal reading = bandOf(sections, SectionType.READING);
        return listening == null || reading == null ? null : listening.min(reading);
    }

    private static BigDecimal bandOf(Collection<AttemptSectionResult> sections, SectionType sectionType) {
        return sections.stream().filter(section -> section.getSectionType() == sectionType)
                .map(AttemptSectionResult::getConvertedScore).filter(Objects::nonNull).findFirst().orElse(null);
    }

    private void requireBeforeDeadline(Instant now) {
        requireInProgress();
        if (sectioned && !now.isBefore(expiresAt)) {
            throw new ConflictException("ATTEMPT_DEADLINE_PASSED", "The deadline to open a section has passed");
        }
    }

    private void requireInProgress() {
        if (status != ExamAttemptStatus.IN_PROGRESS) {
            throw new ConflictException("ATTEMPT_NOT_OPEN",
                    "This exam attempt is %s; its sections can no longer change".formatted(status));
        }
    }
}
