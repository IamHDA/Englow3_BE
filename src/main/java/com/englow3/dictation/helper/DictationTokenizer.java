package com.englow3.dictation.helper;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * What a transcription is compared on: the words of a sentence with the ways of writing the same spoken thing folded
 * together. Speech carries no spelling for a number, so "nine o'clock", "9", "9:00" and "9 AM" are all a correct
 * transcription of the same sound, and so are "thirty dollars" and "$30", "half past three" and "3:30", "first" and
 * "1st". Marking the numeral wrong would be marking the learner's choice of notation, not their listening.
 * <p>
 * Each token remembers which words of the sentence it came from ({@code from}..{@code to}, inclusive indexes into
 * {@link DictationScorer#words}), so a screen can show the learner's own "3:30" against the sentence's "half past
 * three" rather than the canonical form. The web client implements the same rules in
 * {@code features/dictation/utils/diff.ts}; the two must change together, or the score on screen stops being the score
 * the server stores.
 * <p>
 * What is folded, deliberately and no further:
 * <ul>
 * <li>number words to digits - "two hundred and fifty" is 250, "twenty-five" is 25, "a hundred" is 100;</li>
 * <li>ordinals - "first" and "1st", "twenty-first" and "21st";</li>
 * <li>times - "3:30" and "half past three", "quarter past/to"; "o'clock", "am" and "pm" after a number are not words of
 * their own, so "nine", "9 o'clock", "9:00" and "9am" all read as 9;</li>
 * <li>money and percent - "$30" is "30 dollars" ("$1" is "1 dollar"), "£", "€" likewise; "5%" and "per cent" are
 * "percent";</li>
 * <li>hyphenated words - "first-time" is "first time".</li>
 * </ul>
 * Years ("1999" against "nineteen ninety-nine") and decimals spoken as "point" are not folded: each needs a reading of
 * the whole phrase, and no sentence in the catalogue has one yet.
 */
public final class DictationTokenizer {

    /** One comparable unit, and the words of the sentence it stands for. */
    public record Token(String key, int from, int to) {
    }

    private static final String PUNCTUATION = "[\\p{Punct}‘’“”]";
    private static final Pattern EDGES = Pattern.compile("^[^a-z0-9$£€%]+|[^a-z0-9$£€%]+$");
    private static final String AMOUNT = "(\\d{1,3}(?:,\\d{3})+|\\d+)(\\.\\d+)?";
    private static final Pattern CLOCK = Pattern.compile("^(\\d{1,2}):(\\d{2})(am|pm|a\\.m|p\\.m)?$");
    private static final Pattern MONEY_BEFORE = Pattern.compile("^([$£€])" + AMOUNT + "$");
    private static final Pattern MONEY_AFTER = Pattern.compile("^" + AMOUNT + "([$£€])$");
    private static final Pattern PERCENT = Pattern.compile("^" + AMOUNT + "%$");
    private static final Pattern ORDINAL = Pattern.compile("^(\\d+)(st|nd|rd|th)$");
    private static final Pattern HOUR_MARKER = Pattern.compile("^(\\d{1,2})(am|pm|a\\.m|p\\.m)$");
    private static final Pattern NUMBER = Pattern.compile("^" + AMOUNT + "$");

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
    private static final Map<String, String> CURRENCY = Map.of("$", "dollar", "£", "pound", "€", "euro");

    private DictationTokenizer() {
    }

    public static List<Token> tokens(String text) {
        List<Piece> pieces = pieces(text);
        return phrases(numbers(pieces));
    }

    /** The keys alone, which is all a score needs. */
    public static List<String> keys(String text) {
        return tokens(text).stream().map(Token::key).toList();
    }

    /** A token on its way through the passes; {@code value} is set for a whole cardinal number only. */
    private record Piece(String key, Long value, int from, int to) {

        static Piece word(String key, int index) {
            return new Piece(key, null, index, index);
        }

        static Piece number(long value, int from, int to) {
            return new Piece(Long.toString(value), value, from, to);
        }
    }

    /** Splits each word of the sentence into raw pieces, reading the numerals written in it. */
    private static List<Piece> pieces(String text) {
        List<Piece> pieces = new ArrayList<>();
        if (text == null) {
            return pieces;
        }
        int index = 0;
        for (String raw : text.trim().split("\\s+")) {
            if (raw.replaceAll(PUNCTUATION, "").isEmpty()) {
                continue;
            }
            for (String part : raw.toLowerCase(Locale.ROOT).split("[-–—]+")) {
                read(part, index, pieces);
            }
            index++;
        }
        return pieces;
    }

    private static void read(String part, int index, List<Piece> pieces) {
        String core = EDGES.matcher(part).replaceAll("");
        Matcher m;
        if ((m = CLOCK.matcher(core)).matches()) {
            pieces.add(Piece.number(Long.parseLong(m.group(1)), index, index));
            if (!m.group(2).equals("00")) {
                pieces.add(Piece.number(Long.parseLong(m.group(2)), index, index));
            }
        } else if ((m = MONEY_BEFORE.matcher(core)).matches()) {
            money(m.group(1), m.group(2), m.group(3), index, pieces);
        } else if ((m = MONEY_AFTER.matcher(core)).matches()) {
            money(m.group(3), m.group(1), m.group(2), index, pieces);
        } else if ((m = PERCENT.matcher(core)).matches()) {
            pieces.add(amount(m.group(1), m.group(2), index));
            pieces.add(Piece.word("percent", index));
        } else if ((m = ORDINAL.matcher(core)).matches()) {
            pieces.add(Piece.word("#" + Long.parseLong(m.group(1)), index));
        } else if ((m = HOUR_MARKER.matcher(core)).matches()) {
            pieces.add(Piece.number(Long.parseLong(m.group(1)), index, index));
        } else if ((m = NUMBER.matcher(core)).matches()) {
            pieces.add(amount(m.group(1), m.group(2), index));
        } else {
            String word = part.replaceAll(PUNCTUATION, "");
            if (!word.isEmpty()) {
                pieces.add(Piece.word(word, index));
            }
        }
    }

    private static void money(String symbol, String whole, String fraction, int index, List<Piece> pieces) {
        Piece amount = amount(whole, fraction, index);
        String unit = CURRENCY.get(symbol);
        pieces.add(amount);
        pieces.add(Piece.word(Long.valueOf(1).equals(amount.value()) ? unit : unit + "s", index));
    }

    private static Piece amount(String whole, String fraction, int index) {
        long value = Long.parseLong(whole.replace(",", ""));
        return fraction == null ? Piece.number(value, index, index) : Piece.word(value + fraction, index);
    }

    private enum Kind {
        NONE, UNIT, TEEN, TENS, HUNDRED, SCALE
    }

    /** Folds runs of number words into one number: "two hundred and fifty" is 250, "five thirty" stays 5 and 30. */
    private static List<Piece> numbers(List<Piece> pieces) {
        List<Piece> out = new ArrayList<>();
        int i = 0;
        while (i < pieces.size()) {
            Piece start = pieces.get(i);
            if (start.key().equals("zero")) {
                out.add(Piece.number(0, start.from(), start.to()));
                i++;
                continue;
            }
            long total = 0;
            long current = 0;
            Kind last = Kind.NONE;
            boolean ordinal = false;
            int j = i;
            while (j < pieces.size() && !ordinal) {
                String word = pieces.get(j).key();
                if (j == i && word.equals("a") && j + 1 < pieces.size() && isScaleWord(pieces.get(j + 1).key())) {
                    current = 1;
                    last = Kind.UNIT;
                    j++;
                    continue;
                }
                if (word.equals("and") && (last == Kind.HUNDRED || last == Kind.SCALE) && j + 1 < pieces.size()
                        && startsSmallNumber(pieces.get(j + 1).key())) {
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
                out.add(start);
                i++;
                continue;
            }
            long number = total + current;
            int to = pieces.get(j - 1).to();
            out.add(ordinal ? new Piece("#" + number, null, start.from(), to) : Piece.number(number, start.from(), to));
            i = j;
        }
        return out;
    }

    /** Time phrases, and the words that only say a number is a time or a percentage. */
    private static List<Token> phrases(List<Piece> pieces) {
        List<Piece> out = new ArrayList<>();
        int i = 0;
        while (i < pieces.size()) {
            Piece piece = pieces.get(i);
            String key = piece.key();
            if ((key.equals("half") || key.equals("quarter")) && i + 2 < pieces.size()) {
                String relation = pieces.get(i + 1).key();
                Long hour = pieces.get(i + 2).value();
                boolean past = relation.equals("past");
                boolean to = relation.equals("to") && key.equals("quarter");
                if ((past || to) && hour != null && hour >= 1 && hour <= 12) {
                    int end = pieces.get(i + 2).to();
                    long h = past ? hour : (hour == 1 ? 12 : hour - 1);
                    long minutes = key.equals("half") ? 30 : past ? 15 : 45;
                    out.add(Piece.number(h, piece.from(), end));
                    out.add(Piece.number(minutes, piece.from(), end));
                    i += 3;
                    continue;
                }
            }
            if ((key.equals("oclock") || key.equals("am") || key.equals("pm")) && !out.isEmpty()) {
                Piece previous = out.get(out.size() - 1);
                if (previous.value() != null && previous.value() < 60) {
                    out.set(out.size() - 1, new Piece(previous.key(), previous.value(), previous.from(), piece.to()));
                    i++;
                    continue;
                }
            }
            if (key.equals("per") && i + 1 < pieces.size() && pieces.get(i + 1).key().equals("cent")) {
                out.add(new Piece("percent", null, piece.from(), pieces.get(i + 1).to()));
                i += 2;
                continue;
            }
            out.add(piece);
            i++;
        }
        return out.stream().map(p -> new Token(p.key(), p.from(), p.to())).toList();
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
