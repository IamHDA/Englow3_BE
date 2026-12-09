package com.englow3.flashcard.helper;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.time.Instant;

import com.englow3.flashcard.entity.FlashcardReview;
import com.englow3.flashcard.entity.FlashcardReview.FlashcardSchedule;
import com.englow3.flashcard.entity.FlashcardReviewStatus;
import com.englow3.flashcard.entity.ReviewRating;

public final class FlashcardSrs {

    private static final BigDecimal MIN_EASE_FACTOR = new BigDecimal("1.30");

    private static final int QUALITY_AGAIN = 2;
    private static final int QUALITY_HARD = 3;
    private static final int QUALITY_GOOD = 4;
    private static final int QUALITY_EASY = 5;

    private static final int FIRST_INTERVAL_DAYS = 1;
    private static final int SECOND_INTERVAL_DAYS = 6;

    private static final Duration RELEARN_DELAY = Duration.ofMinutes(10);

    private static final int MASTERED_REPETITIONS = 4;

    static final int MAX_INTERVAL_DAYS = 36_500;

    private FlashcardSrs() {
    }

    public static FlashcardSchedule schedule(FlashcardReview review, ReviewRating rating, Instant now) {
        BigDecimal easeFactor = nextEaseFactor(review.getEaseFactor(), rating);

        if (rating.isFailure()) {
            return new FlashcardSchedule((short) 0, easeFactor, 0, now.plus(RELEARN_DELAY),
                    FlashcardReviewStatus.LEARNING);
        }

        short repetitions = (short) (review.getRepetitions() + 1);
        int intervalDays = nextIntervalDays(review.getIntervalDays(), repetitions, easeFactor);

        return new FlashcardSchedule(repetitions, easeFactor, intervalDays, now.plus(Duration.ofDays(intervalDays)),
                statusFor(repetitions));
    }

    private static int nextIntervalDays(int currentIntervalDays, short repetitions, BigDecimal easeFactor) {
        if (repetitions == 1) {
            return FIRST_INTERVAL_DAYS;
        }
        if (repetitions == 2) {
            return SECOND_INTERVAL_DAYS;
        }
        BigDecimal next = BigDecimal.valueOf(currentIntervalDays).multiply(easeFactor).setScale(0,
                RoundingMode.CEILING);
        return next.min(BigDecimal.valueOf(MAX_INTERVAL_DAYS)).intValueExact();
    }

    private static BigDecimal nextEaseFactor(BigDecimal current, ReviewRating rating) {
        int quality = qualityOf(rating);
        BigDecimal gap = BigDecimal.valueOf(5 - quality);
        BigDecimal delta = new BigDecimal("0.10")
                .subtract(gap.multiply(new BigDecimal("0.08").add(gap.multiply(new BigDecimal("0.02")))));

        BigDecimal next = current.add(delta).setScale(2, RoundingMode.HALF_UP);
        return next.max(MIN_EASE_FACTOR);
    }

    private static int qualityOf(ReviewRating rating) {
        return switch (rating) {
            case AGAIN -> QUALITY_AGAIN;
            case HARD -> QUALITY_HARD;
            case GOOD -> QUALITY_GOOD;
            case EASY -> QUALITY_EASY;
        };
    }

    private static FlashcardReviewStatus statusFor(short repetitions) {
        if (repetitions >= MASTERED_REPETITIONS) {
            return FlashcardReviewStatus.MASTERED;
        }
        return repetitions >= 2 ? FlashcardReviewStatus.REVIEW : FlashcardReviewStatus.LEARNING;
    }
}
