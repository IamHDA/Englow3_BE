package com.englow3.flashcard.entity;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Getter;

@Entity
@Table(name = "flashcard_reviews")
@Getter
public class FlashcardReview {

    public static final BigDecimal INITIAL_EASE_FACTOR = new BigDecimal("2.50");

    @Id
    private UUID id;

    @Column(name = "user_id", nullable = false, updatable = false)
    private UUID userId;

    @Column(name = "flashcard_id", nullable = false, updatable = false)
    private UUID flashcardId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private FlashcardReviewStatus status;

    @Column(nullable = false)
    private short repetitions;

    @Column(name = "ease_factor", nullable = false)
    private BigDecimal easeFactor;

    @Column(name = "interval_days", nullable = false)
    private int intervalDays;

    @Column(name = "due_at", nullable = false)
    private Instant dueAt;

    @Column(name = "lapse_count", nullable = false)
    private int lapseCount;

    @Column(name = "last_reviewed_at")
    private Instant lastReviewedAt;

    protected FlashcardReview() {
    }

    public static FlashcardReview unseen(UUID userId, UUID flashcardId, Instant now) {
        FlashcardReview review = new FlashcardReview();
        review.id = UUID.randomUUID();
        review.userId = userId;
        review.flashcardId = flashcardId;
        review.status = FlashcardReviewStatus.NEW;
        review.repetitions = 0;
        review.easeFactor = INITIAL_EASE_FACTOR;
        review.intervalDays = 0;
        review.dueAt = now;
        review.lapseCount = 0;
        return review;
    }

    public boolean schedulesAnswer(ReviewRating rating, Instant now) {
        return rating.isFailure() || !now.isBefore(dueAt);
    }

    public void applySchedule(ReviewRating rating, FlashcardSchedule schedule, Instant now) {
        if (rating.isFailure()
                && (status == FlashcardReviewStatus.REVIEW || status == FlashcardReviewStatus.MASTERED)) {
            lapseCount++;
        }
        this.repetitions = schedule.repetitions();
        this.easeFactor = schedule.easeFactor();
        this.intervalDays = schedule.intervalDays();
        this.dueAt = schedule.dueAt();
        this.status = schedule.status();
        this.lastReviewedAt = now;
    }

    public record FlashcardSchedule(short repetitions, BigDecimal easeFactor, int intervalDays, Instant dueAt,
            FlashcardReviewStatus status) {
    }
}
