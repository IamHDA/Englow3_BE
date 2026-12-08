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
import jakarta.persistence.Version;

@Entity
@Table(name = "exams")
@Getter
public class Exam extends BasePersistedEntity {

    @Version
    private long authoringVersion;
    @Column(name = "authoring_updated_at", nullable = false)
    private Instant authoringUpdatedAt;

    public void requireAuthoringVersion(long version) {
        requireEditable();
        if (authoringVersion != version) {
            throw new ConflictException("CONTENT_CHANGED", "This paper changed. Reload before saving again");
        }
    }

    public void touchContent(Instant now) {
        requireEditable();
        authoringUpdatedAt = now;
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

    @Enumerated(EnumType.STRING)
    @Column(name = "learning_purpose")
    private ExamPurpose learningPurpose;

    @Column(name = "duration_seconds", nullable = false)
    private int durationSeconds;

    @Column(name = "max_raw_score", nullable = false)
    private BigDecimal maxRawScore;

    @Column(name = "pass_score")
    private BigDecimal passScore;

    @Column(name = "submission_window_seconds")
    private Integer submissionWindowSeconds;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private ExamStatus status;

    @Column(name = "created_by_user_id", nullable = false, updatable = false)
    private UUID createdByUserId;

    @Column(name = "published_at")
    private Instant publishedAt;

    @Column(name = "created_at", insertable = false, updatable = false)
    private Instant createdAt;

    @Embedded
    private ReviewTrail review = new ReviewTrail();

    public ReviewTrail getReview() {
        if (review == null) {
            review = new ReviewTrail();
        }
        return review;
    }

    protected Exam() {
    }

    public static Exam draft(String title, String description, ExamType examType, CertificateType certificateType,
            CertificateVariant certificateVariant, TargetLevel targetLevel, int durationSeconds, BigDecimal maxRawScore,
            BigDecimal passScore, UUID createdByUserId, Instant now) {
        // ------------- [1]. The certificate type and variant must agree -------------
        requireCoherentCertificate(certificateType, certificateVariant);

        // ------------- [2]. Build the draft -------------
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
        exam.authoringUpdatedAt = now;
        return exam;
    }

    public void requireEditable() {
        if (status != ExamStatus.DRAFT && status != ExamStatus.REJECTED) {
            throw new ConflictException("EXAM_NOT_EDITABLE",
                    "Only a draft or rejected paper can be edited; this one is %s".formatted(status));
        }
    }

    public void updateDraft(String title, String description, ExamType examType, CertificateType certificateType,
            CertificateVariant certificateVariant, TargetLevel targetLevel, int durationSeconds, BigDecimal maxRawScore,
            BigDecimal passScore) {
        // ------------- [1]. Only an editable paper, with a coherent certificate -------------
        requireEditable();
        requireCoherentCertificate(certificateType, certificateVariant);

        // ------------- [2]. Overwrite the draft's fields -------------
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

    public void meantFor(ExamPurpose purpose) {
        requireEditable();
        if (purpose != null && examType != ExamType.LEVEL_CHECK) {
            throw new BadRequestException("EXAM_PURPOSE_NOT_APPLICABLE",
                    "Only a level-check paper is written for a learning purpose");
        }
        this.learningPurpose = purpose;
    }

    public static final int MIN_SUBMISSION_WINDOW_SECONDS = 3600;
    public static final int MAX_SUBMISSION_WINDOW_SECONDS = 30 * 24 * 3600;

    public void allowSittingsOver(int windowSeconds) {
        requireEditable();
        if (windowSeconds < MIN_SUBMISSION_WINDOW_SECONDS || windowSeconds > MAX_SUBMISSION_WINDOW_SECONDS) {
            throw new BadRequestException("EXAM_SUBMISSION_WINDOW_INVALID",
                    "A submission window is between %d seconds (1 hour) and %d seconds (30 days)"
                            .formatted(MIN_SUBMISSION_WINDOW_SECONDS, MAX_SUBMISSION_WINDOW_SECONDS));
        }
        this.submissionWindowSeconds = windowSeconds;
    }

    public void clearSubmissionWindow() {
        requireEditable();
        this.submissionWindowSeconds = null;
    }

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

    public void approve(UUID reviewerId, long sectionCount, long questionCount, BigDecimal sectionsRawTotal,
            List<Integer> incompleteQuestionOrderNos, long productiveSectionCount, Instant now) {
        requirePendingReview("approved");
        requireSittable(sectionCount, questionCount, sectionsRawTotal, incompleteQuestionOrderNos,
                productiveSectionCount);
        this.status = ExamStatus.PUBLISHED;
        this.publishedAt = now;
        getReview().markApproved(reviewerId, now);
    }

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

    private void requireSittable(long sectionCount, long questionCount, BigDecimal sectionsRawTotal,
            List<Integer> incompleteQuestionOrderNos, long productiveSectionCount) {
        if (sectionCount == 0) {
            throw new ConflictException("EXAM_HAS_NO_SECTION", "A paper with no section cannot be published");
        }
        if (questionCount == 0) {
            throw new ConflictException("EXAM_HAS_NO_QUESTION", "A paper with no question cannot be published");
        }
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

    private static void requireCoherentCertificate(CertificateType type, CertificateVariant variant) {
        // ------------- [1]. No certificate type: no variant either -------------
        if (type == null) {
            if (variant != null) {
                throw new BadRequestException("EXAM_VARIANT_WITHOUT_CERTIFICATE",
                        "A paper with no certificate type cannot carry a certificate variant");
            }
            return;
        }
        // ------------- [2]. A certificate type needs one of its own variants -------------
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
