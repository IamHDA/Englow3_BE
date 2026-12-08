package com.englow3.progress.helper;

import java.time.LocalDate;
import java.util.List;

public final class StudyStreak {

    private StudyStreak() {
    }

    public static int count(List<LocalDate> studyDays, LocalDate today) {
        // ------------- [1]. No study day, or none since yesterday, means no streak -------------
        if (studyDays.isEmpty()) {
            return 0;
        }

        LocalDate mostRecent = studyDays.get(0);
        if (mostRecent.isBefore(today.minusDays(1))) {
            return 0;
        }

        // ------------- [2]. Count consecutive days back from the most recent one -------------
        int streak = 0;
        LocalDate expected = mostRecent;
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
