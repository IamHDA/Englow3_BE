package com.englow3.exam.entity;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import com.englow3.shared.error.BadRequestException;
import com.englow3.shared.error.ConflictException;
import com.englow3.shared.persistence.BasePersistedEntity;

import jakarta.persistence.Column;
import jakarta.persistence.Embedded;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;
import lombok.Getter;

/**
 * The one content entity with rules. No {@code @Setter} / {@code @Data}: those would regenerate setters for exactly the
 * fields the rules guard - {@code status} and {@code publishedAt}.
 */
@Entity
@Table(name = "exams")
@Getter
public class Exam extends BasePersistedEntity {

    @jakarta.persistence.Version
    private long authoringVersion;
    @Column(name = "authoring_updated_at", nullable = false)
    private Instant authoringUpdatedAt = Instant.now();

    public void requireAuthoringVersion(long version) {
        requireEditable();
        if (authoringVersion != version) {
            throw new ConflictException("CONTENT_CHANGED", "This paper changed. Reload before saving again");
        }
    }

    public void touchContent() {
        requireEditable();
        authoringUpdatedAt = Instant.now();
    }

    @Column(nullable = false)
    private String title;

    @Column(nullable = false)
    private String description;

    @Enumerated(EnumType.STRING)
    @Column(name = "exam_type", nullable = false)
    private ExamType examType;

    @Enumerated(EnumType.STRING)
    @Column(name = "certificate_type")
    private CertificateType certificateType;

    @Enumerated(EnumType.STRING)
    @Column(name = "certificate_variant")
    private CertificateVariant certificateVariant;

    @Enumerated(EnumType.STRING)
    @Column(name = "target_level")
    private TargetLevel targetLevel;

    /** The learners a level-check paper is written for; null for the general paper and for every other type. */
    @Enumerated(EnumType.STRING)
    @Column(name = "learning_purpose")
    private ExamPurpose learningPurpose;

    @Column(name = "duration_seconds", nullable = false)
    private int durationSeconds;

    /**
     * Entered rather than derived: no section exists at create time. {@code publish()} is what makes the two agree.
     */
    @Column(name = "max_raw_score", nullable = false)
    private BigDecimal maxRawScore;

    @Column(name = "pass_score")
    private BigDecimal passScore;

    /**
     * How long a learner has, from starting, to hand in every section. Null is a single sitting: one clock, scored on
     * submit.
     */
    @Column(name = "submission_window_seconds")
    private Integer submissionWindowSeconds;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private ExamStatus status;

    @Column(name = "created_by_user_id", nullable = false, updatable = false)
    private UUID createdByUserId;

    @Column(name = "published_at")
    private Instant publishedAt;

    /** Filled by the column default, never by this application - hence not insertable. */
    @Column(name = "created_at", insertable = false, updatable = false)
    private Instant createdAt;

    @Embedded
    private ReviewTrail review = new ReviewTrail();

    /**
     * Never null. Hibernate loads an embeddable whose columns are all null as {@code null}, which overrides the
     * initializer above - so every draft read back before its first review had no trail, and submitting it failed.
     */
    public ReviewTrail getReview() {
        if (review == null) {
            review = new ReviewTrail();
        }
        return review;
    }

    protected Exam() {
    }

    /**
     * A shell only: title, type and scoring, no section. The paper is unusable until content is seeded and
     * {@code publish()} accepts it.
     */
    public static Exam draft(String title, String description, ExamType examType, CertificateType certificateType,
            CertificateVariant certificateVariant, TargetLevel targetLevel, int durationSeconds, BigDecimal maxRawScore,
            BigDecimal passScore, UUID createdByUserId) {
        requireCoherentCertificate(certificateType, certificateVariant);

        Exam exam = new Exam();
        exam.id = UUID.randomUUID();
        exam.title = title;
        exam.description = description;
        exam.examType = examType;
        exam.certificateType = certificateType;
        exam.certificateVariant = certificateVariant;
        exam.targetLevel = targetLevel;
        exam.durationSeconds = durationSeconds;
        exam.maxRawScore = maxRawScore;
        exam.passScore = passScore;
        exam.status = ExamStatus.DRAFT;
        exam.createdByUserId = createdByUserId;
        return exam;
    }

    /**
     * The shared guard behind both {@code updateDraft(...)} and content authoring ({@code AdminExamService
     * .replaceContent}): a published paper is immutable, attempts snapshot it. One method rather than the same check
     * copied into each caller.
     */
    /**
     * REJECTED is editable as well, and has to be: turning a paper back into a state its author cannot change would
     * make the note unanswerable and the rejection a dead end.
     */
    public void requireEditable() {
        if (status != ExamStatus.DRAFT && status != ExamStatus.REJECTED) {
            throw new ConflictException("EXAM_NOT_EDITABLE",
                    "Only a draft or rejected paper can be edited; this one is %s".formatted(status));
        }
    }

    /**
     * Correcting the shell, draft only. A published paper is immutable on purpose: its attempts' answers and scores
     * point at its questions, so an edit afterwards would let a sat paper change underneath its own results. Allowing
     * it later needs real paper versioning - a published version the attempts keep pointing at - which does not exist
     * yet. A counter that never moved ({@code exams.version_number}) was dropped by V121 rather than kept for it.
     */
    public void updateDraft(String title, String description, ExamType examType, CertificateType certificateType,
            CertificateVariant certificateVariant, TargetLevel targetLevel, int durationSeconds, BigDecimal maxRawScore,
            BigDecimal passScore) {
        requireEditable();
        requireCoherentCertificate(certificateType, certificateVariant);

        this.title = title;
        this.description = description;
        this.examType = examType;
        this.certificateType = certificateType;
        this.certificateVariant = certificateVariant;
        this.targetLevel = targetLevel;
        this.durationSeconds = durationSeconds;
        this.maxRawScore = maxRawScore;
        this.passScore = passScore;
    }

    /**
     * Writes the paper for the learners of one purpose, or for every learner with null. Only a level-check paper is
     * chosen by purpose, so set after the type, which it checks.
     */
    public void meantFor(ExamPurpose purpose) {
        requireEditable();
        if (purpose != null && examType != ExamType.LEVEL_CHECK) {
            throw new BadRequestException("EXAM_PURPOSE_NOT_APPLICABLE",
                    "Only a level-check paper is written for a learning purpose");
        }
        this.learningPurpose = purpose;
    }

    /** A window shorter than this is no time to sit a paper in; one longer leaves an attempt open for good. */
    public static final int MIN_SUBMISSION_WINDOW_SECONDS = 3600;
    public static final int MAX_SUBMISSION_WINDOW_SECONDS = 30 * 24 * 3600;

    /** Lets a learner sit this paper over several sittings; see {@link #submissionWindowSeconds}. */
    public void allowSittingsOver(int windowSeconds) {
        requireEditable();
        if (windowSeconds < MIN_SUBMISSION_WINDOW_SECONDS || windowSeconds > MAX_SUBMISSION_WINDOW_SECONDS) {
            throw new BadRequestException("EXAM_SUBMISSION_WINDOW_INVALID",
                    "A submission window is between %d seconds (1 hour) and %d seconds (30 days)"
                            .formatted(MIN_SUBMISSION_WINDOW_SECONDS, MAX_SUBMISSION_WINDOW_SECONDS));
        }
        this.submissionWindowSeconds = windowSeconds;
    }

    /** Back to a single sitting. */
    public void clearSubmissionWindow() {
        requireEditable();
        this.submissionWindowSeconds = null;
    }

    /**
     * The only thing that sets {@code status} to PUBLISHED and stamps {@code publishedAt}. It weighs plain numbers and
     * a plain list the service read for it - the entity touches no repository - and refuses a paper that would be
     * unusable once learners can sit it: nothing to sit, a scoring scale that does not add up, or a question that
     * cannot be graded. {@code incompleteQuestionOrderNos} covers three shapes at once - no option, no correct option,
     * or (SINGLE_CHOICE only) more than one correct option - because none of the three has a passable answer key, and a
     * paper can carry many of them at once, so the caller needs the list, not just a yes/no. A written or spoken
     * question without a task type is on that list too: the grader cannot be told what it marks.
     *
     * @param productiveSectionCount
     *            the paper's Writing and Speaking sections, which are marked after the sitting and so need a submission
     *            window
     */
    public void publish(long sectionCount, long questionCount, BigDecimal sectionsRawTotal,
            List<Integer> incompleteQuestionOrderNos, long productiveSectionCount, Instant now) {
        if (status != ExamStatus.DRAFT) {
            throw new ConflictException("EXAM_NOT_DRAFT",
                    "Only a draft paper can be published; this one is %s".formatted(status));
        }
        requireSittable(sectionCount, questionCount, sectionsRawTotal, incompleteQuestionOrderNos,
                productiveSectionCount);
        this.status = ExamStatus.PUBLISHED;
        this.publishedAt = now;
    }

    /**
     * Sends the paper to an administrator. Checked against the same rules as publication, and deliberately at this end
     * of the workflow: a reviewer asked to read a paper with no questions learns nothing they can act on, while the
     * author is the one who can fix it. Allowed from REJECTED so a corrected paper goes back into the queue.
     */
    public void submitForReview(long sectionCount, long questionCount, BigDecimal sectionsRawTotal,
            List<Integer> incompleteQuestionOrderNos, long productiveSectionCount, Instant now) {
        if (status != ExamStatus.DRAFT && status != ExamStatus.REJECTED) {
            throw new ConflictException("EXAM_NOT_SUBMITTABLE",
                    "Only a draft or rejected paper can be submitted; this one is %s".formatted(status));
        }
        requireSittable(sectionCount, questionCount, sectionsRawTotal, incompleteQuestionOrderNos,
                productiveSectionCount);
        this.status = ExamStatus.PENDING_REVIEW;
        getReview().markSubmitted(now);
    }

    /**
     * Approval publishes in the same step, because they are one decision: a paper an administrator has approved and not
     * published would be a fifth state nobody asked for. The completeness rules are checked again rather than trusted
     * from submission time - the paper's sections live in other tables that this row cannot see.
     */
    public void approve(UUID reviewerId, long sectionCount, long questionCount, BigDecimal sectionsRawTotal,
            List<Integer> incompleteQuestionOrderNos, long productiveSectionCount, Instant now) {
        requirePendingReview("approved");
        requireSittable(sectionCount, questionCount, sectionsRawTotal, incompleteQuestionOrderNos,
                productiveSectionCount);
        this.status = ExamStatus.PUBLISHED;
        this.publishedAt = now;
        getReview().markApproved(reviewerId, now);
    }

    /**
     * @param note
     *            why, in the reviewer's words. Required: "rejected" on its own gives the author nothing to change, and
     *            the next submission would be a guess.
     */
    public void reject(UUID reviewerId, String note, Instant now) {
        requirePendingReview("rejected");
        getReview().markRejected(reviewerId, note, now);
        this.status = ExamStatus.REJECTED;
    }

    private void requirePendingReview(String verb) {
        if (status != ExamStatus.PENDING_REVIEW) {
            throw new ConflictException("EXAM_NOT_PENDING_REVIEW",
                    "Only a paper waiting on review can be %s; this one is %s".formatted(verb, status));
        }
    }

    /** What makes a paper usable once learners can sit it: something to sit, and a scale that adds up. */
    private void requireSittable(long sectionCount, long questionCount, BigDecimal sectionsRawTotal,
            List<Integer> incompleteQuestionOrderNos, long productiveSectionCount) {
        if (sectionCount == 0) {
            throw new ConflictException("EXAM_HAS_NO_SECTION", "A paper with no section cannot be published");
        }
        if (questionCount == 0) {
            throw new ConflictException("EXAM_HAS_NO_QUESTION", "A paper with no question cannot be published");
        }
        // compareTo, not equals: BigDecimal.equals also compares scale, so 200.0 and 200.00 would disagree.
        if (sectionsRawTotal.compareTo(maxRawScore) != 0) {
            throw new ConflictException("EXAM_SCORE_MISMATCH",
                    "Section scores total %s but the paper declares %s".formatted(sectionsRawTotal, maxRawScore));
        }
        if (certificateType == CertificateType.TOEIC && productiveSectionCount > 0) {
            throw new ConflictException("EXAM_TOEIC_LISTENING_READING_ONLY",
                    "A TOEIC paper has Listening and Reading sections only: it cannot carry a Writing or Speaking section");
        }
        if (productiveSectionCount > 0 && submissionWindowSeconds == null) {
            throw new ConflictException("EXAM_PRODUCTIVE_NEEDS_WINDOW",
                    "A paper with a Writing or Speaking section needs a submission window: its answers are marked after they are handed in");
        }
        if (!incompleteQuestionOrderNos.isEmpty()) {
            throw new ConflictException("EXAM_HAS_INCOMPLETE_QUESTION",
                    "Question(s) at order_no %s cannot be graded: a choice question needs two or more options with a correct one (exactly one on a single-choice question, not all of them on a multiple-choice one), a text-entry question needs an accepted answer, a matching question needs exactly one entry of its set's list, and a written or spoken response question needs its task type"
                            .formatted(incompleteQuestionOrderNos));
        }
    }

    /**
     * Retiring a paper, from draft or from publication. There is no delete: every foreign key into this row is
     * {@code on delete restrict}, so a paper anyone has ever sat cannot be removed - and one nobody has sat is still
     * worth keeping for the record.
     */
    /**
     * Undoes an archive. Back to where it was: a paper that had been published returns to the library as it was -
     * published content is never edited, so it needs no second review - and one that never was goes back to draft.
     * Archiving used to be one-way; a mistaken click could only be undone in the database.
     */
    public void restore() {
        if (status != ExamStatus.ARCHIVED) {
            throw new ConflictException("EXAM_NOT_ARCHIVED", "Only an archived paper can be restored");
        }
        this.status = publishedAt != null ? ExamStatus.PUBLISHED : ExamStatus.DRAFT;
    }

    public void archive() {
        if (status == ExamStatus.ARCHIVED) {
            throw new ConflictException("EXAM_ALREADY_ARCHIVED", "This paper is already archived");
        }
        this.status = ExamStatus.ARCHIVED;
    }

    /**
     * A variant belongs to exactly one certificate, and the schema says so nowhere - both columns are plain varchar
     * with no check constraint, so this is the only thing standing between the API and an IELTS paper labelled L&R.
     */
    private static void requireCoherentCertificate(CertificateType type, CertificateVariant variant) {
        if (type == null) {
            if (variant != null) {
                throw new BadRequestException("EXAM_VARIANT_WITHOUT_CERTIFICATE",
                        "A paper with no certificate type cannot carry a certificate variant");
            }
            return;
        }
        if (variant == null) {
            throw new BadRequestException("EXAM_CERTIFICATE_VARIANT_REQUIRED",
                    "A %s paper must say which variant it is".formatted(type));
        }
        boolean belongs = switch (type) {
            case TOEIC -> variant == CertificateVariant.LR;
            case IELTS -> variant == CertificateVariant.ACADEMIC || variant == CertificateVariant.GENERAL;
        };
        if (!belongs) {
            throw new BadRequestException("EXAM_CERTIFICATE_VARIANT_MISMATCH",
                    "%s has no variant %s".formatted(type, variant));
        }
    }
}
