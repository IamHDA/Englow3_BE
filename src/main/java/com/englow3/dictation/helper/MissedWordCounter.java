package com.englow3.dictation.helper;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public final class MissedWordCounter {

    private MissedWordCounter() {
    }

    public record MissedWord(String word, long missedCount, long correctCount, int accuracyPercent) {
    }

    public static List<MissedWord> count(List<String[]> attempts, int limit) {
        // ------------- [1]. Per expected word, count how often it was typed right and wrong -------------
        Map<String, long[]> tally = new LinkedHashMap<>();

        for (String[] attempt : attempts) {
            List<String> words = DictationScorer.words(attempt[0]);
            List<DictationTokenizer.Token> expected = DictationTokenizer.tokens(attempt[0]);
            List<String> actual = DictationTokenizer.keys(attempt[1]);

            for (int i = 0; i < expected.size(); i++) {
                DictationTokenizer.Token token = expected.get(i);
                if (i > 0 && expected.get(i - 1).from() == token.from() && expected.get(i - 1).to() == token.to()) {
                    continue;
                }
                boolean correct = true;
                for (int k = i; k < expected.size() && expected.get(k).from() == token.from()
                        && expected.get(k).to() == token.to(); k++) {
                    correct &= k < actual.size() && actual.get(k).equals(expected.get(k).key());
                }
                String word = String.join(" ", words.subList(token.from(), token.to() + 1));
                long[] counts = tally.computeIfAbsent(word, ignored -> new long[2]);
                if (correct) {
                    counts[0]++;
                } else {
                    counts[1]++;
                }
            }
        }

        // ------------- [2]. Keep words missed at least once, with their accuracy -------------
        List<MissedWord> missed = new ArrayList<>();
        tally.forEach((word, counts) -> {
            if (counts[1] == 0) {
                return;
            }
            long total = counts[0] + counts[1];
            missed.add(new MissedWord(word, counts[1], counts[0], (int) Math.round(100.0 * counts[0] / total)));
        });

        // ------------- [3]. Least accurate first, then most often missed -------------
        missed.sort(Comparator.comparingInt(MissedWord::accuracyPercent)
                .thenComparing(Comparator.comparingLong(MissedWord::missedCount).reversed()));

        return missed.size() > limit ? missed.subList(0, limit) : missed;
    }
}
