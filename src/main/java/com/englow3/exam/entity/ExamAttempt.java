package com.englow3.exam.entity;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashSet;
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
import jakarta.persistence.Version;
import lombok.Getter;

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

    /** The one clock of a single sitting; for an attempt with a submission window it is the deadline. */
    @Column(name = "expires_at", nullable = false, updatable = false)
    private Instant expiresAt;

    /**
     * When every section must be handed in, for a paper with a submission window or a practice of Writing or Speaking
     * parts (where it is the practice's own expiry); null for a single sitting, which runs on {@link #expiresAt} alone.
     * Each section also has a clock of its own, capped by this.
     */
    @Column(name = "deadline_at", updatable = false)
    private Instant deadlineAt;

    @Version
    private long version;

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

    /** The last time the browser said it was still on this sitting; null reads as the start. */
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

    /** The clock this attempt runs on; null only for an untimed practice. */
    @Column(name = "time_limit_seconds", updatable = false)
    private Integer timeLimitSeconds;

    /** The parts a practice covers. Empty for a full attempt, which covers the whole paper. */
    @ElementCollection(fetch = FetchType.EAGER)
    @CollectionTable(name = "exam_attempt_parts", joinColumns = @JoinColumn(name = "exam_attempt_id"))
    @Column(name = "section_part_id", nullable = false)
    private Set<UUID> partIds = new HashSet<>();

    /**
     * How long an untimed practice stays open. It still needs a deadline: an abandoned practice is then finalized by
     * the deadline worker like any other attempt, instead of blocking the next start on that paper forever.
     */
    public static final Duration UNTIMED_PRACTICE_WINDOW = Duration.ofHours(24);

    /**
     * How long grading may take once the submission deadline has passed. Marks that never come - an answer the grader
     * gave up on, a review nobody picked up - would otherwise hold the attempt in AWAITING_GRADES for good.
     */
    public static final Duration GRADING_WINDOW = Duration.ofDays(7);

    protected ExamAttempt() {
    }

    public static ExamAttempt start(Exam exam, UUID userId, int questionCount, Instant now) {
        return start(exam, userId, questionCount, exam.getMaxRawScore(), now);
    }

    /**
     * A full attempt scored out of {@code maxRawScore}, which is what the paper's questions actually carry. The paper's
     * declared maximum is not always that - a band scale of 9 over 80 one-point questions, or 990 over questions that
     * add up to 200 - and a percentage taken against the declared figure reads 888% or 20% for a perfect paper.
     */
    public static ExamAttempt start(Exam exam, UUID userId, int questionCount, BigDecimal maxRawScore, Instant now) {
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
        if (exam.getSubmissionWindowSeconds() != null) {
            attempt.deadlineAt = now.plusSeconds(exam.getSubmissionWindowSeconds());
            attempt.expiresAt = attempt.deadlineAt;
        }
        return attempt;
    }

    /**
     * A practice over some of the paper's parts. Its totals are those of the chosen parts, not the paper's - a practice
     * of one part scored out of the whole paper's maximum would read as a failure however well it went.
     */
    public static ExamAttempt startPractice(Exam exam, UUID userId, Collection<UUID> partIds, int questionCount,
            BigDecimal maxRawScore, Integer timeLimitSeconds, Instant now) {
        if (partIds.isEmpty()) {
            throw new IllegalArgumentException("A practice covers at least one part");
        }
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

    /**
     * A practice whose parts include Writing or Speaking. Those are marked by grading, so it is handed in section by
     * section and settled like an attempt over a submission window; its deadline is its own expiry, which also caps
     * every section's clock. It has sections only for the skills its parts belong to, and never a band: see
     * {@link #settle}.
     */
    public static ExamAttempt startSectionedPractice(Exam exam, UUID userId, Collection<UUID> partIds,
            int questionCount, BigDecimal maxRawScore, Integer timeLimitSeconds, Instant now) {
        ExamAttempt attempt = startPractice(exam, userId, partIds, questionCount, maxRawScore, timeLimitSeconds, now);
        attempt.deadlineAt = attempt.expiresAt;
        return attempt;
    }

    /** The browser is still on this sitting. */
    public void touch(Instant now) {
        if (status == ExamAttemptStatus.IN_PROGRESS && (lastSeenAt == null || now.isAfter(lastSeenAt))) {
            lastSeenAt = now;
        }
    }

    public Instant lastSeen() {
        return lastSeenAt != null ? lastSeenAt : startedAt;
    }

    /**
     * A full sitting nobody has been at for {@code grace}. A practice is never abandoned in this sense: it can be left
     * and resumed, that being the difference between practising and sitting the test. Nor is an attempt with a
     * submission window: leaving between sections is what it is for.
     */
    public boolean isAbandoned(Instant now, Duration grace) {
        return mode == ExamAttemptMode.FULL && deadlineAt == null && status == ExamAttemptStatus.IN_PROGRESS
                && !now.isBefore(lastSeen().plus(grace));
    }

    public boolean isPractice() {
        return mode == ExamAttemptMode.PRACTICE;
    }

    /** Handed in section by section, each on its own clock, rather than as one sitting. */
    public boolean isSectioned() {
        return deadlineAt != null;
    }

    /** Whether a start asking for this mode, these parts and this clock would get this very attempt back. */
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
        // Never above a hundred: a paper whose declared maximum is below what its questions award would otherwise
        // show a score beyond full marks.
        this.scorePercentage = maxRawScore.signum() == 0 ? BigDecimal.ZERO
                : rawScore.multiply(BigDecimal.valueOf(100)).divide(maxRawScore, 2, java.math.RoundingMode.HALF_UP)
                        .min(BigDecimal.valueOf(100));
        this.correctAnswerCount = correctAnswerCount;
    }

    public void recordConvertedScore(BigDecimal score) {
        if (status != ExamAttemptStatus.SCORED || isPractice())
            throw new ConflictException("ATTEMPT_CONVERSION_NOT_AVAILABLE",
                    "Only a scored full sitting can receive a converted score");
        if (convertedScore != null && convertedScore.compareTo(score) != 0)
            throw new ConflictException("ATTEMPT_ALREADY_CONVERTED", "A recorded conversion is immutable");
        convertedScore = java.util.Objects.requireNonNull(score);
    }

    public void expire(Instant now) {
        if (status == ExamAttemptStatus.IN_PROGRESS && !now.isBefore(expiresAt)) {
            status = ExamAttemptStatus.EXPIRED;
        }
    }

    /**
     * Opens a section, in any order, once. The section's own clock runs {@code limitSeconds} from now but never past
     * the attempt's deadline.
     * <p>
     * A practice has no section clocks: it runs on the clock the learner chose when starting it, or on none, and every
     * section it covers stays open until the practice itself ends. A learner who chose "no limit" is never shown a
     * countdown; one who chose an hour has that hour for all the parts, not the paper's minutes for each.
     */
    public void openSection(AttemptSectionResult section, int limitSeconds, Instant now) {
        requireInProgress();
        if (deadlineAt != null && !now.isBefore(deadlineAt)) {
            throw new ConflictException("ATTEMPT_DEADLINE_PASSED", "The deadline to open a section has passed");
        }
        Instant clockEnd = isPractice() ? expiresAt : now.plusSeconds(limitSeconds);
        section.open(now, deadlineAt != null && deadlineAt.isBefore(clockEnd) ? deadlineAt : clockEnd);
    }

    /** Hands a section in and locks it. */
    public void submitSection(AttemptSectionResult section, Instant now) {
        requireInProgress();
        section.submit(now);
    }

    /**
     * Hands in a section marked on the spot, as Listening and Reading are, with the points it earned and its band, if
     * it has one.
     */
    public void submitSection(AttemptSectionResult section, BigDecimal rawScore, int correctAnswerCount,
            BigDecimal band, Instant now) {
        submitSection(section, now);
        section.mark(rawScore, correctAnswerCount, band);
    }

    /**
     * Takes in the marks of a handed-in Writing or Speaking section: the points its answers earned and its band, if it
     * has one. Called again after an administrator's correction, it replaces them.
     *
     * @param answers
     *            every answer of the section, all marked
     */
    public void markSection(AttemptSectionResult section, Collection<AttemptAnswer> answers, BigDecimal band) {
        if (answers.stream().anyMatch(AttemptAnswer::isAwaitingMarks)) {
            throw new ConflictException("SECTION_MARKS_PENDING", "A section is scored once every answer has its marks");
        }
        BigDecimal rawScore = answers.stream().map(AttemptAnswer::getAwardedRawScore).reduce(BigDecimal.ZERO,
                BigDecimal::add);
        int correctAnswerCount = (int) answers.stream().filter(AttemptAnswer::isCorrect).count();
        section.mark(rawScore, correctAnswerCount, band);
    }

    /** Whether the learner can still give answers in this section: the attempt is open, and so is the section. */
    public void requireSectionOpen(AttemptSectionResult section, Instant now) {
        requireInProgress();
        section.requireOpen(now);
    }

    /**
     * Whether the learner may still change the answers saved for this section. The same as {@link #requireSectionOpen},
     * except that a section whose clock has run out reads SECTION_EXPIRED: its draft is what the sweep hands in, so
     * nothing may be added to it any more.
     */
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

    /**
     * Leaves a section out. The only one a paper allows is Speaking on a LEVEL_CHECK: the roadmap then combines the
     * written sections alone, whereas IELTS needs all four skills (D-IELTS-6). The rule is here rather than a flag on
     * {@code exam_sections} because an administrator could then switch it on for an IELTS paper.
     *
     * @param examType
     *            the type of the paper this attempt sits, which the attempt does not hold
     */
    public void skipSection(AttemptSectionResult section, ExamType examType) {
        requireInProgress();
        if (examType != ExamType.LEVEL_CHECK || section.getSectionType() != SectionType.SPEAKING) {
            throw new ConflictException("SECTION_NOT_SKIPPABLE",
                    "Only the Speaking section of a level check can be skipped");
        }
        section.skip();
    }

    /**
     * Ends a practice handed in section by section because the learner started another one on the same paper. A
     * practice is history only, so it is closed rather than handed in: a section not yet handed in is closed with what
     * it has, no draft is sent for marking, and the attempt ends EXPIRED as if its own clock had run out. What was
     * already handed in keeps its marks.
     * <p>
     * A full attempt with a submission window is the test itself and cannot be set aside: it is finished section by
     * section or ends at its deadline (D-IELTS-10).
     */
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

    /**
     * Whether every section is submitted or skipped. The attempt's sections are the paper's, so all of them are
     * required except a skipped one. No sections at all is not complete: that would score an attempt nobody sat.
     */
    public boolean allRequiredSectionsIn(Collection<AttemptSectionResult> sections) {
        return !sections.isEmpty() && sections.stream().allMatch(AttemptSectionResult::isComplete);
    }

    /**
     * Moves an attempt with a submission window on from what its sections show; any number of calls with the same
     * sections change nothing more. A single-sitting attempt is left alone: {@link #score} and {@link #expire} still
     * decide it.
     * <ul>
     * <li>every required section in and none awaiting marks: SCORED, the points being those of the sections and the
     * converted score the IELTS overall band where the sections have one (never for a practice);</li>
     * <li>every required section in, some awaiting marks: AWAITING_GRADES, or EXPIRED once {@link #GRADING_WINDOW}
     * after the deadline has passed - what is marked stays, so the provisional result is kept;</li>
     * <li>a required section missing once the deadline has passed: EXPIRED, closing any section still open;</li>
     * <li>already SCORED: the totals and the overall band follow the sections again, as after an administrator's
     * correction of a mark; the scored time stays.</li>
     * </ul>
     */
    public void settle(Collection<AttemptSectionResult> sections, Instant now) {
        if (deadlineAt == null) {
            return;
        }
        if (status == ExamAttemptStatus.SCORED) {
            total(rawScoreOf(sections), correctAnswerCountOf(sections));
            convertedScore = overallBand(sections);
            return;
        }
        if (status != ExamAttemptStatus.IN_PROGRESS && status != ExamAttemptStatus.AWAITING_GRADES) {
            return;
        }
        if (!allRequiredSectionsIn(sections)) {
            if (!now.isBefore(deadlineAt)) {
                sections.forEach(section -> section.expire(now));
                status = ExamAttemptStatus.EXPIRED;
            }
            return;
        }
        if (submittedAt == null) {
            submittedAt = sections.stream().map(AttemptSectionResult::getSubmittedAt).filter(Objects::nonNull)
                    .max(Comparator.naturalOrder()).orElse(now);
        }
        if (sections.stream().anyMatch(AttemptSectionResult::isAwaitingMarks)) {
            status = now.isBefore(deadlineAt.plus(GRADING_WINDOW)) ? ExamAttemptStatus.AWAITING_GRADES
                    : ExamAttemptStatus.EXPIRED;
            return;
        }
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

    /**
     * The IELTS overall band: the mean of the four skills' bands, once each has one. Only an IELTS paper's sections get
     * bands, so any other paper has none, and a practice covers chosen parts rather than whole skills.
     */
    private BigDecimal overallBand(Collection<AttemptSectionResult> sections) {
        if (isPractice() || sections.size() < SectionType.values().length
                || sections.stream().anyMatch(section -> section.getConvertedScore() == null)) {
            return null;
        }
        return IeltsBand.mean(sections.stream().map(AttemptSectionResult::getConvertedScore).toList());
    }

    /**
     * The provisional IELTS band of an attempt over the four skills: the lower of Listening and Reading, known as soon
     * as both are handed in, before the marked skills are. Null until then, and for a practice or a paper whose
     * sections carry no bands.
     */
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

    private void requireInProgress() {
        if (status != ExamAttemptStatus.IN_PROGRESS) {
            throw new ConflictException("ATTEMPT_NOT_OPEN",
                    "This exam attempt is %s; its sections can no longer change".formatted(status));
        }
    }
}
