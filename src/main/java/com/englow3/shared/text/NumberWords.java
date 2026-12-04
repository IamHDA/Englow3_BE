package com.englow3.shared.text;

import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Reads an English number written in words: "two hundred and fifty" is 250, "twenty-five" (once split at the hyphen) is
 * 25, "a hundred" is 100, "twenty-first" is the ordinal 21. Pure language mechanics with no notion of what the number
 * is for, so the dictation scorer and the typed-answer comparison read numbers the same way.
 * <p>
 * Only a run that forms one number is read: "five thirty" is the 5 alone (the caller decides whether the 30 after it
 * makes a time), and a run ends after its first ordinal word, so "first second" is 1st then 2nd.
 */
public final class NumberWords {

    /**
     * One number read from a run of words.
     *
     * @param value
     *            the number
     * @param ordinal
     *            whether the run ended in an ordinal word ("first", "twenty-first", "hundredth")
     * @param end
     *            the index just after the last word of the run
     */
    public record Run(long value, boolean ordinal, int end) {
    }

    private static final Map<String, Integer> UNITS = Map.of("one", 1, "two", 2, "three", 3, "four", 4, "five", 5,
            "six", 6, "seven", 7, "eight", 8, "nine", 9);
    private static final Map<String, Integer> TEENS = Map.of("ten", 10, "eleven", 11, "twelve", 12, "thirteen", 13,
            "fourteen", 14, "fifteen", 15, "sixteen", 16, "seventeen", 17, "eighteen", 18, "nineteen", 19);
    private static final Map<String, Integer> TENS = Map.of("twenty", 20, "thirty", 30, "forty", 40, "fifty", 50,
            "sixty", 60, "seventy", 70, "eighty", 80, "ninety", 90);
    private static final Map<String, Integer> SCALES = Map.of("thousand", 1_000, "million", 1_000_000);
    private static final Map<String, Integer> ORDINAL_UNITS = Map.of("first", 1, "second", 2, "third", 3, "fourth", 4,
            "fifth", 5, "sixth", 6, "seventh", 7, "eighth", 8, "ninth", 9);
    private static final Map<String, Integer> ORDINAL_TEENS = Map.of("tenth", 10, "eleventh", 11, "twelfth", 12,
            "thirteenth", 13, "fourteenth", 14, "fifteenth", 15, "sixteenth", 16, "seventeenth", 17, "eighteenth", 18,
            "nineteenth", 19);
    private static final Map<String, Integer> ORDINAL_TENS = Map.of("twentieth", 20, "thirtieth", 30, "fortieth", 40,
            "fiftieth", 50, "sixtieth", 60, "seventieth", 70, "eightieth", 80, "ninetieth", 90);
    private static final Map<String, Integer> ORDINAL_SCALES = Map.of("thousandth", 1_000, "millionth", 1_000_000);

    private enum Kind {
        NONE, UNIT, TEEN, TENS, HUNDRED, SCALE
    }

    private NumberWords() {
    }

    /**
     * The number whose words start at {@code start}, or empty when the word there does not start one. The words are
     * expected lower-case and without punctuation; anything else (a numeral, a word) simply ends the run.
     */
    public static Optional<Run> read(List<String> words, int start) {
        if (words.get(start).equals("zero")) {
            return Optional.of(new Run(0, false, start + 1));
        }
        long total = 0;
        long current = 0;
        Kind last = Kind.NONE;
        boolean ordinal = false;
        int j = start;
        while (j < words.size() && !ordinal) {
            String word = words.get(j);
            if (j == start && word.equals("a") && j + 1 < words.size() && isScaleWord(words.get(j + 1))) {
                current = 1;
                last = Kind.UNIT;
                j++;
                continue;
            }
            if (word.equals("and") && (last == Kind.HUNDRED || last == Kind.SCALE) && j + 1 < words.size()
                    && startsSmallNumber(words.get(j + 1))) {
                j++;
                continue;
            }
            Kind kind;
            long value;
            if (UNITS.containsKey(word) || ORDINAL_UNITS.containsKey(word)) {
                kind = Kind.UNIT;
                value = UNITS.containsKey(word) ? UNITS.get(word) : ORDINAL_UNITS.get(word);
            } else if (TEENS.containsKey(word) || ORDINAL_TEENS.containsKey(word)) {
                kind = Kind.TEEN;
                value = TEENS.containsKey(word) ? TEENS.get(word) : ORDINAL_TEENS.get(word);
            } else if (TENS.containsKey(word) || ORDINAL_TENS.containsKey(word)) {
                kind = Kind.TENS;
                value = TENS.containsKey(word) ? TENS.get(word) : ORDINAL_TENS.get(word);
            } else if (word.equals("hundred") || word.equals("hundredth")) {
                kind = Kind.HUNDRED;
                value = 100;
            } else if (SCALES.containsKey(word) || ORDINAL_SCALES.containsKey(word)) {
                kind = Kind.SCALE;
                value = SCALES.containsKey(word) ? SCALES.get(word) : ORDINAL_SCALES.get(word);
            } else {
                break;
            }
            boolean fits = switch (kind) {
                case UNIT -> last == Kind.NONE || last == Kind.TENS || last == Kind.HUNDRED || last == Kind.SCALE;
                case TEEN, TENS -> last == Kind.NONE || last == Kind.HUNDRED || last == Kind.SCALE;
                case HUNDRED -> (last == Kind.UNIT || last == Kind.TEEN || last == Kind.TENS) && current < 100;
                case SCALE -> last != Kind.NONE && last != Kind.SCALE && current > 0;
                case NONE -> false;
            };
            if (!fits) {
                break;
            }
            switch (kind) {
                case HUNDRED -> current *= 100;
                case SCALE -> {
                    total += current * value;
                    current = 0;
                }
                default -> current += value;
            }
            ordinal = isOrdinal(word);
            last = kind;
            j++;
        }
        if (last == Kind.NONE) {
            return Optional.empty();
        }
        return Optional.of(new Run(total + current, ordinal, j));
    }

    private static boolean isScaleWord(String word) {
        return word.equals("hundred") || SCALES.containsKey(word);
    }

    private static boolean startsSmallNumber(String word) {
        return UNITS.containsKey(word) || TEENS.containsKey(word) || TENS.containsKey(word)
                || ORDINAL_UNITS.containsKey(word) || ORDINAL_TEENS.containsKey(word) || ORDINAL_TENS.containsKey(word);
    }

    private static boolean isOrdinal(String word) {
        return ORDINAL_UNITS.containsKey(word) || ORDINAL_TEENS.containsKey(word) || ORDINAL_TENS.containsKey(word)
                || word.equals("hundredth") || ORDINAL_SCALES.containsKey(word);
    }
}
