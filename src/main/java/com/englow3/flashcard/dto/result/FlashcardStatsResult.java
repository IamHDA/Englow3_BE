package com.englow3.flashcard.dto.result;

import java.util.List;

import com.englow3.flashcard.query.FlashcardStatsQuery.DailyActivity;
import com.englow3.flashcard.query.FlashcardStatsQuery.DifficultCard;
import com.englow3.flashcard.query.FlashcardStatsQuery.SessionSummary;

public record FlashcardStatsResult(int periodDays, long cardsStudied, int retentionPercent, long studySeconds,
        int streakDays, List<DailyActivity> activity, List<DifficultCard> difficultCards,
        List<SessionSummary> history) {
}
