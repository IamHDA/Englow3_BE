package com.englow3.dictation.entity;

import java.time.Instant;
import java.util.UUID;

import com.englow3.dictation.dto.command.CreateDictationLessonCommand;
import com.englow3.shared.error.ConflictException;
import com.englow3.shared.error.ForbiddenException;

import jakarta.persistence.Column;
import jakarta.persistence.Embedded;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Getter;
import jakarta.persistence.Version;

@Entity
@Table(name = "dictation_lessons")
@Getter
public class DictationLesson {

    @Version
    private long version;

    @Column(name = "authoring_updated_at", nullable = false)
    private Instant authoringUpdatedAt;

    @Id
    private UUID id;

    @Column(nullable = false, unique = true)
    private String slug;

    @Column(nullable = false)
    private String title;

    @Column(nullable = false)
    private String topic;

    @Column(name = "target_level")
    private String targetLevel;
    private String certificateType;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private DictationLessonStatus status;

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

    protected DictationLesson() {
    }

    public static DictationLesson draft(String slug, String title, String topic, String targetLevel,
            UUID createdByUserId, Instant now) {
        DictationLesson lesson = new DictationLesson();
        lesson.id = UUID.randomUUID();
        lesson.slug = slug;
        lesson.title = title;
        lesson.topic = topic;
        lesson.targetLevel = targetLevel;
        lesson.status = DictationLessonStatus.DRAFT;
        lesson.createdByUserId = createdByUserId;
        lesson.authoringUpdatedAt = now;
        return lesson;
    }

    public void publish(long sentenceCount, Instant now) {
        if (status != DictationLessonStatus.DRAFT) {
            throw new ConflictException("DICTATION_LESSON_NOT_DRAFT",
                    "Only a draft lesson can be published; this one is %s".formatted(status));
        }
        requireNotEmpty(sentenceCount);
        this.status = DictationLessonStatus.PUBLISHED;
        this.publishedAt = now;
    }

    public void submitForReview(long sentenceCount, Instant now) {
        if (status != DictationLessonStatus.DRAFT && status != DictationLessonStatus.REJECTED) {
            throw new ConflictException("DICTATION_LESSON_NOT_SUBMITTABLE",
                    "Only a draft or rejected lesson can be submitted; this one is %s".formatted(status));
        }
        requireNotEmpty(sentenceCount);
        this.status = DictationLessonStatus.PENDING_REVIEW;
        getReview().markSubmitted(now);
    }

    public void approve(UUID reviewerId, long sentenceCount, Instant now) {
        requirePendingReview("approved");
        requireNotEmpty(sentenceCount);
        this.status = DictationLessonStatus.PUBLISHED;
        this.publishedAt = now;
        getReview().markApproved(reviewerId, now);
    }

    public void reject(UUID reviewerId, String note, Instant now) {
        requirePendingReview("rejected");
        getReview().markRejected(reviewerId, note, now);
        this.status = DictationLessonStatus.REJECTED;
    }

    private void requirePendingReview(String verb) {
        if (status != DictationLessonStatus.PENDING_REVIEW) {
            throw new ConflictException("DICTATION_LESSON_NOT_PENDING_REVIEW",
                    "Only a lesson waiting on review can be %s; this one is %s".formatted(verb, status));
        }
    }

    private static void requireNotEmpty(long sentenceCount) {
        if (sentenceCount == 0) {
            throw new ConflictException("DICTATION_LESSON_EMPTY", "A lesson with no sentences cannot be published");
        }
    }

    public void requireAppendable(boolean callerIsAdministrator) {
        switch (status) {
            case DRAFT, REJECTED -> {
            }
            case PUBLISHED -> {
                if (!callerIsAdministrator) {
                    throw new ForbiddenException("DICTATION_LESSON_LIVE_ADMIN_ONLY",
                            "Only an administrator can add to a published lesson");
                }
            }
            case PENDING_REVIEW, ARCHIVED -> throw new ConflictException("DICTATION_LESSON_NOT_EDITABLE",
                    "Nothing can be added to a lesson that is %s".formatted(status));
        }
    }

    public void updateDraft(CreateDictationLessonCommand source, long expectedVersion, Instant now) {
        // ------------- [1]. Only an unpublished draft or rejected item, at the version the editor loaded -------------
        if ((status != DictationLessonStatus.DRAFT && status != DictationLessonStatus.REJECTED)
                || publishedAt != null) {
            throw new ConflictException("CONTENT_NOT_EDITABLE",
                    "Only an unpublished draft or rejected item can be edited");
        }
        if (version != expectedVersion) {
            throw new ConflictException("CONTENT_CHANGED", "This item changed. Reload before saving again");
        }
        // ------------- [2]. Overwrite its fields -------------
        this.slug = source.slug();
        this.title = source.title();
        this.topic = source.topic();
        this.targetLevel = source.targetLevel();
        this.certificateType = source.certificateType();
        authoringUpdatedAt = now;
    }

    public void touchContent(Instant now) {
        authoringUpdatedAt = now;
    }

    public void restore() {
        if (status != DictationLessonStatus.ARCHIVED) {
            throw new ConflictException("DICTATION_LESSON_NOT_ARCHIVED", "Only an archived lesson can be restored");
        }
        this.status = publishedAt != null ? DictationLessonStatus.PUBLISHED : DictationLessonStatus.DRAFT;
    }

    public void archive() {
        if (status == DictationLessonStatus.ARCHIVED) {
            throw new ConflictException("DICTATION_LESSON_ALREADY_ARCHIVED", "This lesson is already archived");
        }
        this.status = DictationLessonStatus.ARCHIVED;
    }

    public void prepareFor(String certificateType) {
        this.certificateType = certificateType;
    }
}
