package com.englow3.dictation.helper;

import java.time.LocalDate;
import java.util.List;

// Same rule as progress.api.StudyStreak; progress depends on dictation.api, so dictation cannot call it.
public final class StudyStreak {

    private StudyStreak() {
    }

    public static int count(List<LocalDate> studyDays, LocalDate today) {
        // ------------- [1]. No study today or yesterday: the streak is broken -------------
        if (studyDays.isEmpty() || studyDays.get(0).isBefore(today.minusDays(1))) {
            return 0;
        }

        // ------------- [2]. Count back day by day until a day is missing -------------
        int streak = 0;
        LocalDate expected = studyDays.get(0);
        for (LocalDate day : studyDays) {
            if (day.equals(expected)) {
                streak++;
                expected = expected.minusDays(1);
            } else if (day.isBefore(expected)) {
                break;
            }
        }
        return streak;
    }
}
