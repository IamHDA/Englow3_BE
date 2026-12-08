package com.englow3.flashcard.service;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.UUID;

import org.springframework.stereotype.Service;

import com.englow3.flashcard.dto.result.FlashcardStatsResult;
import com.englow3.flashcard.helper.StudyStreak;
import com.englow3.flashcard.query.FlashcardStatsQuery;
import com.englow3.shared.persistence.ParallelReads;
import com.englow3.shared.time.StudyCalendar;
import com.englow3.user.api.UserDirectory;

import lombok.RequiredArgsConstructor;

@Service
@RequiredArgsConstructor
public class FlashcardStatsService {

    private static final int DIFFICULT_CARD_LIMIT = 10;
    private static final int HISTORY_LIMIT = 20;

    private static final int STREAK_LOOKBACK_DAYS = 365;

    private final FlashcardStatsQuery statsQuery;
    private final UserDirectory userDirectory;
    private final ParallelReads reads;
    private final Clock clock;
    private final StudyCalendar calendar;

    public FlashcardStatsResult statsFor(int periodDays) {
        // ------------- [1]. The period to look at -------------
        UUID userId = userDirectory.requireCurrentUserId();
        Instant now = clock.instant();
        LocalDate today = calendar.today();
        Instant from = now.minus(periodDays, ChronoUnit.DAYS);

        // ------------- [2]. Run every query in parallel -------------
        var studyDays = reads
                .fork(() -> statsQuery.studyDays(userId, now.minus(STREAK_LOOKBACK_DAYS, ChronoUnit.DAYS)));
        var summaryRead = reads.fork(() -> statsQuery.periodSummary(userId, from));
        var activityByDay = reads.fork(() -> statsQuery.activityByDay(userId, from));
        var difficultCards = reads.fork(() -> statsQuery.difficultCards(userId, DIFFICULT_CARD_LIMIT));
        var history = reads.fork(() -> statsQuery.history(userId, HISTORY_LIMIT));

        // ------------- [3]. Derive the streak and assemble -------------
        FlashcardStatsQuery.PeriodSummary summary = summaryRead.get();
        return new FlashcardStatsResult(periodDays, summary.cardsStudied(), summary.retentionPercent(),
                summary.studySeconds(), StudyStreak.count(studyDays.get(), today), activityByDay.get(),
                difficultCards.get(), history.get());
    }
}
