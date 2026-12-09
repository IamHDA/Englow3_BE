package com.englow3.dictation.helper;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

public final class DictationScorer {

    private static final String PUNCTUATION = "[\\p{Punct}‘’“”]";

    public static final BigDecimal COMPLETION_THRESHOLD = BigDecimal.valueOf(80);

    private DictationScorer() {
    }

    public static boolean cleared(BigDecimal accuracyPercent) {
        return accuracyPercent != null && accuracyPercent.compareTo(COMPLETION_THRESHOLD) >= 0;
    }

    public record Score(BigDecimal accuracyPercent, int correctWordCount, int totalWordCount) {
    }

    public static List<String> words(String text) {
        if (text == null) {
            return List.of();
        }
        List<String> words = new ArrayList<>();
        for (String token : text.trim().split("\\s+")) {
            String cleaned = token.replaceAll(PUNCTUATION, "").toLowerCase(Locale.ROOT);
            if (!cleaned.isEmpty()) {
                words.add(cleaned);
            }
        }
        return words;
    }

    public static Score score(String expected, String actual) {
        List<String> expectedWords = DictationTokenizer.keys(expected);
        List<String> actualWords = DictationTokenizer.keys(actual);

        int correct = longestCommonSubsequence(expectedWords, actualWords);

        int outOf = Math.max(expectedWords.size(), actualWords.size());
        BigDecimal accuracy = expectedWords.isEmpty() ? BigDecimal.ZERO
                : BigDecimal.valueOf(correct).multiply(BigDecimal.valueOf(100)).divide(BigDecimal.valueOf(outOf), 2,
                        RoundingMode.HALF_UP);
        return new Score(accuracy, correct, expectedWords.size());
    }

    private static int longestCommonSubsequence(List<String> left, List<String> right) {
        int[] previous = new int[right.size() + 1];
        for (String word : left) {
            int[] current = new int[right.size() + 1];
            for (int j = 1; j <= right.size(); j++) {
                current[j] = word.equals(right.get(j - 1)) ? previous[j - 1] + 1
                        : Math.max(previous[j], current[j - 1]);
            }
            previous = current;
        }
        return previous[right.size()];
    }
}
