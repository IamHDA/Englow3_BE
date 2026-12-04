package com.englow3.dictation.helper;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Which words a learner keeps getting wrong, counted across their recent transcriptions. Nothing stores a per-word
 * result - an attempt keeps the answer and the score, not a breakdown - so this recomputes it from the pairs. That is
 * deliberate: storing a row per word would multiply the attempt table by the length of every sentence, to answer one
 * screen. It reuses {@link DictationTokenizer} and {@link DictationScorer#words} rather than splitting text itself, so
 * "what is a word" and "when do two match" each have one definition.
 */
public final class MissedWordCounter {

    private MissedWordCounter() {
    }

    public record MissedWord(String word, long missedCount, long correctCount, int accuracyPercent) {
    }

    /**
     * @param attempts
     *            pairs of (expected sentence, what the learner typed)
     * @param limit
     *            how many of the worst words to return
     */
    public static List<MissedWord> count(List<String[]> attempts, int limit) {
        Map<String, long[]> tally = new LinkedHashMap<>();

        for (String[] attempt : attempts) {
            List<String> words = DictationScorer.words(attempt[0]);
            List<DictationTokenizer.Token> expected = DictationTokenizer.tokens(attempt[0]);
            List<String> actual = DictationTokenizer.keys(attempt[1]);

            // Compared on tokens, so "9" typed for "nine" is not a miss. A token can stand for several words ("half
            // past
            // three") and several tokens for one word ("3:30"), so the tally is kept per stretch of the sentence: the
            // stretch is right when every token in it is. Only the first token of a stretch opens it.
            for (int i = 0; i < expected.size(); i++) {
                DictationTokenizer.Token token = expected.get(i);
                if (i > 0 && expected.get(i - 1).from() == token.from() && expected.get(i - 1).to() == token.to()) {
                    continue;
                }
                boolean correct = true;
                for (int k = i; k < expected.size() && expected.get(k).from() == token.from()
                        && expected.get(k).to() == token.to(); k++) {
                    // A word beyond the end of what they typed is missed, not mistyped - both count against it, and
                    // the distinction is not one the screen shows.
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

        List<MissedWord> missed = new ArrayList<>();
        tally.forEach((word, counts) -> {
            if (counts[1] == 0) {
                return;
            }
            long total = counts[0] + counts[1];
            missed.add(new MissedWord(word, counts[1], counts[0], (int) Math.round(100.0 * counts[0] / total)));
        });

        // Worst first, and by accuracy rather than by raw misses: a word missed twice out of two is a bigger problem
        // than one missed three times out of thirty.
        missed.sort(Comparator.comparingInt(MissedWord::accuracyPercent)
                .thenComparing(Comparator.comparingLong(MissedWord::missedCount).reversed()));

        return missed.size() > limit ? missed.subList(0, limit) : missed;
    }
}
