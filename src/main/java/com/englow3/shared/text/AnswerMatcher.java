package com.englow3.shared.text;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Whether a typed answer says the same thing as an accepted one. Both are read into a canonical form in which different
 * notations of one thing coincide - "15 May", "May 15th" and "the fifteenth of May"; "6.30 pm", "6:30 p.m." and
 * "18:30"; "£150", "150 pounds" and "£150.00"; "thirteen" and "13" - while different things stay different. A learner
 * who wrote the right answer in another accepted notation has the answer right; marking the notation would be marking
 * typing, not English.
 * <p>
 * What is forgiven, and nothing else:
 * <ul>
 * <li>case, repeated whitespace, curly against straight quotes, punctuation around the answer or a word ("10.",
 * "\"ten\""), a hyphen against a space between words ("seventy-two", "seventy two"), and "1,000" against "1000";</li>
 * <li>number words against digits ("two hundred and fifty", "a hundred") and word against numeric ordinals
 * ("eighteenth", "18th"); an ordinal never equals a cardinal, so "first" is not "1";</li>
 * <li>dates: a day and a month in either order, ordinal or not, with an optional "the" before the day and "of" after
 * it, and the usual month abbreviations ("15 Feb", "Sept 3");</li>
 * <li>times: "6.30", "6:30", "six thirty", "half past six", "quarter to seven", "9 o'clock"; "am"/"pm" in any spelling
 * ("PM", "p.m.", attached or not), and the 24-hour clock ("18:30" is 6:30 pm). An accepted time without a marker
 * accepts the same clock time with either marker; an accepted time with one (or a 24-hour time past noon) needs the
 * same half of the day;</li>
 * <li>money: "£", "$" and "€" against pounds, dollars and euros (singular or plural), with or without ".00"; a bare
 * number is never an amount of money;</li>
 * <li>"%", "percent" and "per cent";</li>
 * <li>simple fractions: "1/3" against "one third" and "a third", "a half", "three quarters";</li>
 * <li>ranges: "30-40", "30 - 40", "30 to 40", "thirty to forty".</li>
 * </ul>
 * An extra or missing word is never forgiven: "the library" is not "library", because the only "the" and "of" that are
 * dropped are those of a date. Spelling variants and plurals other than currency names are not forgiven either.
 */
public final class AnswerMatcher {

    /** One unit of the canonical form. */
    private sealed interface Token permits Word, Time {

        /** Whether this token, read from an accepted answer, accepts {@code given}, read from the learner's. */
        boolean accepts(Token given);
    }

    /** Anything that is compared exactly: a word, a number, an ordinal ("#18"), a date, an amount, a range dash. */
    private record Word(String key) implements Token {

        @Override
        public boolean accepts(Token given) {
            return equals(given);
        }
    }

    /** A clock time on the 12-hour dial, with the half of the day when the answer says which. */
    private record Time(int hour, int minute, Half half) implements Token {

        @Override
        public boolean accepts(Token given) {
            return given instanceof Time time && time.hour == hour && time.minute == minute
                    && (half == Half.ANY || half == time.half);
        }
    }

    private enum Half {
        ANY, AM, PM
    }

    /** A piece of the answer on its way through the passes below. */
    private sealed interface Piece permits Text, Num, Decimal, Clock {
    }

    private record Text(String key) implements Piece {
    }

    /** A whole number; {@code spelled} when it was written in words, which only "six thirty" as a time cares about. */
    private record Num(long value, boolean spelled) implements Piece {
    }

    /** A numeral with a decimal part: an amount after a currency, else "6.30" is a time when it can be one. */
    private record Decimal(String whole, String fraction) implements Piece {
    }

    private record Clock(int hour, int minute, Half half) implements Piece {
    }

    private static final String AMOUNT = "(\\d{1,3}(?:,\\d{3})+|\\d+)(?:\\.(\\d+))?";
    private static final Pattern DOTTED_MARKER = Pattern.compile("(?<!\\p{L})([ap])\\.\\s?m\\b\\.?");
    private static final Pattern ATTACHED_MARKER = Pattern.compile("(\\d)([ap]m)\\b");
    private static final Pattern LEADING_EDGE = Pattern.compile("^(?:(?![-.]\\d)[^\\p{L}\\p{N}$£€%'])+");
    private static final Pattern TRAILING_EDGE = Pattern.compile("[^\\p{L}\\p{N}$£€%']+$");
    private static final Pattern CLOCK = Pattern.compile("^(\\d{1,2}):(\\d{2})$");
    private static final Pattern MONEY_BEFORE = Pattern.compile("^([$£€])" + AMOUNT + "$");
    private static final Pattern MONEY_AFTER = Pattern.compile("^" + AMOUNT + "([$£€])$");
    private static final Pattern PERCENT = Pattern.compile("^" + AMOUNT + "%$");
    private static final Pattern ORDINAL = Pattern.compile("^(\\d{1,9})(st|nd|rd|th)$");
    private static final Pattern FRACTION = Pattern.compile("^(\\d{1,9})/(\\d{1,9})$");
    private static final Pattern NUMBER = Pattern.compile("^" + AMOUNT + "$");
    private static final Pattern DAY_WITH_ZERO = Pattern.compile("^0[1-9]$");

    private static final Map<String, String> CURRENCY_WORDS = Map.of("pound", "£", "pounds", "£", "dollar", "$",
            "dollars", "$", "euro", "€", "euros", "€");
    private static final Set<String> CURRENCY_SYMBOLS = Set.of("$", "£", "€");
    private static final Map<String, String> MONTHS = Map.ofEntries(Map.entry("january", "january"),
            Map.entry("jan", "january"), Map.entry("february", "february"), Map.entry("feb", "february"),
            Map.entry("march", "march"), Map.entry("mar", "march"), Map.entry("april", "april"),
            Map.entry("apr", "april"), Map.entry("may", "may"), Map.entry("june", "june"), Map.entry("jun", "june"),
            Map.entry("july", "july"), Map.entry("jul", "july"), Map.entry("august", "august"),
            Map.entry("aug", "august"), Map.entry("september", "september"), Map.entry("sep", "september"),
            Map.entry("sept", "september"), Map.entry("october", "october"), Map.entry("oct", "october"),
            Map.entry("november", "november"), Map.entry("nov", "november"), Map.entry("december", "december"),
            Map.entry("dec", "december"));
    /** Abbreviations that are read as a month even outside a date; "jan", "mar" and "may" are also words or names. */
    private static final Set<String> STANDALONE_MONTH_ABBREVIATIONS = Set.of("feb", "apr", "jun", "jul", "aug", "sep",
            "sept", "oct", "nov", "dec");
    private static final Map<String, Integer> DENOMINATORS = Map.ofEntries(Map.entry("half", 2), Map.entry("halves", 2),
            Map.entry("#3", 3), Map.entry("thirds", 3), Map.entry("quarter", 4), Map.entry("quarters", 4),
            Map.entry("#4", 4), Map.entry("fourths", 4), Map.entry("#5", 5), Map.entry("fifths", 5), Map.entry("#6", 6),
            Map.entry("sixths", 6), Map.entry("#7", 7), Map.entry("sevenths", 7), Map.entry("#8", 8),
            Map.entry("eighths", 8), Map.entry("#9", 9), Map.entry("ninths", 9), Map.entry("#10", 10),
            Map.entry("tenths", 10));

    private AnswerMatcher() {
    }

    /**
     * Whether {@code given} is the answer {@code accepted} stands for. Not symmetric: an accepted "6:30" accepts "6:30
     * pm", but an accepted "6:30 pm" does not accept "6:30". A blank answer never matches.
     */
    public static boolean matches(String accepted, String given) {
        List<Token> expected = tokens(accepted);
        List<Token> actual = tokens(given);
        if (expected.isEmpty() || expected.size() != actual.size()) {
            return false;
        }
        for (int i = 0; i < expected.size(); i++) {
            if (!expected.get(i).accepts(actual.get(i))) {
                return false;
            }
        }
        return true;
    }

    /** The canonical form as text, for tests and diagnostics: "15th May" reads "date:may-15". */
    static String canonical(String text) {
        return String.join(" ", tokens(text).stream().map(AnswerMatcher::describe).toList());
    }

    private static String describe(Token token) {
        return switch (token) {
            case Word word -> word.key();
            case Time time -> "%d:%02d%s".formatted(time.hour(), time.minute(),
                    time.half() == Half.ANY ? "" : time.half().name().toLowerCase(Locale.ROOT));
        };
    }

    private static List<Token> tokens(String text) {
        List<Piece> pieces = pieces(text);
        pieces = numberWords(pieces);
        pieces = money(pieces);
        pieces = times(pieces);
        pieces = dates(pieces);
        pieces = fractions(pieces);
        pieces = ranges(pieces);
        return pieces.stream().map(AnswerMatcher::token).toList();
    }

    // ---- reading the text ----------------------------------------------------------------------------------------

    private static List<Piece> pieces(String text) {
        List<Piece> pieces = new ArrayList<>();
        if (text == null) {
            return pieces;
        }
        String s = text.toLowerCase(Locale.ROOT).replaceAll("[‘’‚‛′`´]", "'").replaceAll("[“”„‟″]", "\"")
                .replaceAll("[‐‑‒–—―−]", "-");
        s = DOTTED_MARKER.matcher(s).replaceAll(" $1m ");
        s = ATTACHED_MARKER.matcher(s).replaceAll("$1 $2");
        s = stripEdges(s.replaceAll("[\\s\\p{Z}]+", " ").strip());
        while (s.length() >= 2 && s.startsWith("'") && s.endsWith("'")) {
            s = stripEdges(s.substring(1, s.length() - 1)).strip();
        }
        if (s.isEmpty()) {
            return pieces;
        }
        for (String raw : s.split(" ")) {
            readWord(raw, pieces);
        }
        return pieces;
    }

    private static void readWord(String raw, List<Piece> pieces) {
        if (raw.matches("-+")) {
            pieces.add(new Text("-"));
            return;
        }
        String word = stripEdges(raw);
        if (word.isEmpty()) {
            if (raw.matches(".*[&+=@#/*<>].*")) {
                pieces.add(new Text(raw));
            }
            return;
        }
        if (word.startsWith("-")) {
            pieces.add(new Text(word));
            return;
        }
        String previous = null;
        for (String part : word.split("-+")) {
            if (part.isEmpty()) {
                continue;
            }
            if (previous != null && (previous.matches(".*\\d.*") || previous.matches("[ap]m"))
                    && part.matches("^[0-9$£€].*")) {
                pieces.add(new Text("-"));
            }
            readPart(part, pieces);
            previous = part;
        }
    }

    private static void readPart(String raw, List<Piece> pieces) {
        String part = stripEdges(raw);
        if (part.length() >= 2 && part.startsWith("'") && part.endsWith("'")) {
            part = stripEdges(part.substring(1, part.length() - 1));
        }
        if (part.isEmpty()) {
            return;
        }
        Matcher m;
        if (part.equals("%")) {
            pieces.add(new Text("percent"));
        } else if (part.equals("o'clock") || part.equals("oclock")) {
            pieces.add(new Text("oclock"));
        } else if ((m = CLOCK.matcher(part)).matches()) {
            pieces.add(clock(m.group(1), m.group(2)).map(Piece.class::cast).orElse(new Text(part)));
        } else if ((m = MONEY_BEFORE.matcher(part)).matches()) {
            pieces.add(new Text(amount(m.group(1), m.group(2), m.group(3))));
        } else if ((m = MONEY_AFTER.matcher(part)).matches()) {
            pieces.add(new Text(amount(m.group(3), m.group(1), m.group(2))));
        } else if ((m = PERCENT.matcher(part)).matches()) {
            pieces.add(number(part.substring(0, part.length() - 1), m.group(1), m.group(2)));
            pieces.add(new Text("percent"));
        } else if ((m = ORDINAL.matcher(part)).matches()) {
            pieces.add(new Text("#" + Long.parseLong(m.group(1))));
        } else if ((m = FRACTION.matcher(part)).matches()) {
            pieces.add(new Text(Long.parseLong(m.group(1)) + "/" + Long.parseLong(m.group(2))));
        } else if ((m = NUMBER.matcher(part)).matches()) {
            pieces.add(number(part, m.group(1), m.group(2)));
        } else {
            pieces.add(new Text(part));
        }
    }

    private static String stripEdges(String text) {
        return TRAILING_EDGE.matcher(LEADING_EDGE.matcher(text).replaceAll("")).replaceAll("");
    }

    /**
     * A numeral as written. A whole number with a leading zero ("0161") stays as typed, so it never equals the number
     * without the zero; so does one too long to be a quantity anyone types as a number.
     */
    private static Piece number(String raw, String whole, String fraction) {
        String digits = whole.replace(",", "");
        if (fraction != null) {
            return new Decimal(digits, fraction);
        }
        if ((digits.length() > 1 && digits.startsWith("0")) || digits.length() > 15) {
            return new Text(raw);
        }
        return new Num(Long.parseLong(digits), false);
    }

    /** "£150", "150£" and "150 pounds" all read "£150"; "£150.00" is "£150". */
    private static String amount(String symbol, String whole, String fraction) {
        BigDecimal value = new BigDecimal(whole.replace(",", "") + (fraction == null ? "" : "." + fraction));
        return symbol + value.stripTrailingZeros().toPlainString();
    }

    /** A clock time written with digits, or empty when it cannot be one ("25:00", "6:75"). */
    private static Optional<Clock> clock(String hour, String minute) {
        int h = Integer.parseInt(hour);
        int m = Integer.parseInt(minute);
        if (h > 23 || m > 59) {
            return Optional.empty();
        }
        if (h == 0) {
            return Optional.of(new Clock(12, m, Half.AM));
        }
        if (h > 12) {
            return Optional.of(new Clock(h - 12, m, Half.PM));
        }
        // "06:30" is the 24-hour clock's way of writing the morning.
        return Optional.of(new Clock(h, m, hour.length() == 2 && hour.startsWith("0") ? Half.AM : Half.ANY));
    }

    // ---- the passes ----------------------------------------------------------------------------------------------

    private static List<Piece> numberWords(List<Piece> pieces) {
        List<String> keys = pieces.stream().map(p -> p instanceof Text text ? text.key() : "").toList();
        List<Piece> out = new ArrayList<>();
        int i = 0;
        while (i < pieces.size()) {
            Optional<NumberWords.Run> run = pieces.get(i) instanceof Text ? NumberWords.read(keys, i)
                    : Optional.empty();
            if (run.isEmpty()) {
                out.add(pieces.get(i));
                i++;
                continue;
            }
            NumberWords.Run r = run.get();
            out.add(r.ordinal() ? new Text("#" + r.value()) : new Num(r.value(), true));
            i = r.end();
        }
        return out;
    }

    /**
     * "150 pounds", "£ 150" and "12.50 euros" become amounts (a decimal before a currency is never a time), and "per
     * cent" is "percent".
     */
    private static List<Piece> money(List<Piece> pieces) {
        List<Piece> out = new ArrayList<>();
        int i = 0;
        while (i < pieces.size()) {
            Piece piece = pieces.get(i);
            Piece next = i + 1 < pieces.size() ? pieces.get(i + 1) : null;
            if (isAmount(piece) && next instanceof Text unit && CURRENCY_WORDS.containsKey(unit.key())) {
                out.add(new Text(amountOf(CURRENCY_WORDS.get(unit.key()), piece)));
                i += 2;
            } else if (piece instanceof Text symbol && CURRENCY_SYMBOLS.contains(symbol.key()) && isAmount(next)) {
                out.add(new Text(amountOf(symbol.key(), next)));
                i += 2;
            } else if (keyOf(piece).equals("per") && next != null && keyOf(next).equals("cent")) {
                out.add(new Text("percent"));
                i += 2;
            } else {
                out.add(piece);
                i++;
            }
        }
        return out;
    }

    private static boolean isAmount(Piece piece) {
        return piece instanceof Num || piece instanceof Decimal;
    }

    private static String amountOf(String symbol, Piece amount) {
        return switch (amount) {
            case Num num -> amount(symbol, Long.toString(num.value()), null);
            case Decimal decimal -> amount(symbol, decimal.whole(), decimal.fraction());
            default -> throw new IllegalArgumentException("Not an amount: " + amount);
        };
    }

    /** Time phrases, the 12-hour markers and "o'clock"; "am" after anything but a time or an hour is the verb. */
    private static List<Piece> times(List<Piece> pieces) {
        List<Piece> out = new ArrayList<>();
        int i = 0;
        while (i < pieces.size()) {
            Piece piece = pieces.get(i);
            String key = piece instanceof Text text ? text.key() : "";
            int skip = key.equals("a") && i + 1 < pieces.size() && keyOf(pieces.get(i + 1)).equals("quarter") ? 1 : 0;
            Optional<Clock> phrase = pastOrTo(pieces, i + skip);
            if (phrase.isPresent()) {
                out.add(phrase.get());
                i += skip + 3;
                continue;
            }
            Piece next = i + 1 < pieces.size() ? pieces.get(i + 1) : null;
            if (piece instanceof Num hour && hour.spelled() && hour.value() >= 1 && hour.value() <= 23
                    && next instanceof Num minute && minute.spelled() && minute.value() >= 10 && minute.value() <= 59) {
                out.add(clock(Long.toString(hour.value()), Long.toString(minute.value())).orElseThrow());
                i += 2;
                continue;
            }
            if (piece instanceof Num hour && hour.value() >= 1 && hour.value() <= 12 && keyOf(next).equals("oclock")) {
                out.add(new Clock((int) hour.value(), 0, Half.ANY));
                i += 2;
                continue;
            }
            if (piece instanceof Decimal decimal && decimal.fraction().length() == 2 && decimal.whole().length() <= 2) {
                Optional<Clock> clock = clock(decimal.whole(), decimal.fraction());
                if (clock.isPresent()) {
                    out.add(clock.get());
                    i++;
                    continue;
                }
            }
            if ((key.equals("am") || key.equals("pm")) && !out.isEmpty()) {
                Optional<Piece> marked = mark(out.get(out.size() - 1), key.equals("am") ? Half.AM : Half.PM);
                if (marked.isPresent()) {
                    out.set(out.size() - 1, marked.get());
                    i++;
                    continue;
                }
            }
            if (key.equals("oclock") && !out.isEmpty() && out.get(out.size() - 1) instanceof Clock) {
                i++;
                continue;
            }
            out.add(piece);
            i++;
        }
        return out;
    }

    /** "half past six", "quarter past six", "quarter to seven" starting at {@code i}. */
    private static Optional<Clock> pastOrTo(List<Piece> pieces, int i) {
        if (i + 2 >= pieces.size()) {
            return Optional.empty();
        }
        String key = keyOf(pieces.get(i));
        String relation = keyOf(pieces.get(i + 1));
        boolean past = relation.equals("past");
        boolean to = relation.equals("to") && key.equals("quarter");
        if (!(key.equals("half") || key.equals("quarter")) || !(past || to) || !(pieces.get(i + 2) instanceof Num hour)
                || hour.value() < 1 || hour.value() > 12) {
            return Optional.empty();
        }
        int h = (int) hour.value();
        int minutes = key.equals("half") ? 30 : past ? 15 : 45;
        return Optional.of(new Clock(past ? h : (h == 1 ? 12 : h - 1), minutes, Half.ANY));
    }

    /**
     * A marker after a time or an hour. A marker that contradicts a 24-hour time ("18:30 am") leaves a token that
     * matches nothing but the same contradiction.
     */
    private static Optional<Piece> mark(Piece previous, Half half) {
        if (previous instanceof Clock clock) {
            if (clock.half() == Half.ANY || clock.half() == half) {
                return Optional.of(new Clock(clock.hour(), clock.minute(), half));
            }
            return Optional.of(new Text("!%d:%02d%s%s".formatted(clock.hour(), clock.minute(), clock.half(), half)));
        }
        if (previous instanceof Num hour && hour.value() >= 1 && hour.value() <= 12) {
            return Optional.of(new Clock((int) hour.value(), 0, half));
        }
        return Optional.empty();
    }

    /** "[the] 15[th] [of] May" and "May [the] 15[th]" become "date:may-15". */
    private static List<Piece> dates(List<Piece> pieces) {
        List<Piece> out = new ArrayList<>();
        int i = 0;
        while (i < pieces.size()) {
            int j = keyOf(pieces.get(i)).equals("the") ? i + 1 : i;
            Optional<Integer> day = j < pieces.size() ? day(pieces.get(j)) : Optional.empty();
            if (day.isPresent()) {
                int k = j + 1 < pieces.size() && keyOf(pieces.get(j + 1)).equals("of") ? j + 2 : j + 1;
                String month = k < pieces.size() ? MONTHS.get(keyOf(pieces.get(k))) : null;
                if (month != null) {
                    out.add(new Text("date:" + month + "-" + day.get()));
                    i = k + 1;
                    continue;
                }
            }
            String month = MONTHS.get(keyOf(pieces.get(i)));
            if (month != null) {
                j = i + 1 < pieces.size() && keyOf(pieces.get(i + 1)).equals("the") ? i + 2 : i + 1;
                day = j < pieces.size() ? day(pieces.get(j)) : Optional.empty();
                if (day.isPresent()) {
                    out.add(new Text("date:" + month + "-" + day.get()));
                    i = j + 1;
                    continue;
                }
            }
            out.add(pieces.get(i));
            i++;
        }
        return out;
    }

    private static Optional<Integer> day(Piece piece) {
        long value;
        if (piece instanceof Num num) {
            value = num.value();
        } else if (piece instanceof Text text && text.key().matches("#\\d+")) {
            value = Long.parseLong(text.key().substring(1));
        } else if (piece instanceof Text text && DAY_WITH_ZERO.matcher(text.key()).matches()) {
            value = Long.parseLong(text.key());
        } else {
            return Optional.empty();
        }
        return value >= 1 && value <= 31 ? Optional.of((int) value) : Optional.empty();
    }

    /** "one third", "a third" and "1/3" read "1/3"; "three quarters" reads "3/4". Nothing larger, nothing reduced. */
    private static List<Piece> fractions(List<Piece> pieces) {
        List<Piece> out = new ArrayList<>();
        int i = 0;
        while (i < pieces.size()) {
            Piece piece = pieces.get(i);
            Integer denominator = i + 1 < pieces.size() ? DENOMINATORS.get(keyOf(pieces.get(i + 1))) : null;
            long numerator = piece instanceof Num num && num.value() >= 1 && num.value() <= 9 ? num.value()
                    : keyOf(piece).equals("a") ? 1 : 0;
            if (denominator != null && numerator > 0) {
                out.add(new Text(numerator + "/" + denominator));
                i += 2;
                continue;
            }
            out.add(piece);
            i++;
        }
        return out;
    }

    /**
     * "to" between two quantities is a range dash, so "30 to 40" is "30-40". A dash anywhere else is punctuation and is
     * dropped.
     */
    private static List<Piece> ranges(List<Piece> pieces) {
        List<Piece> out = new ArrayList<>();
        for (int i = 0; i < pieces.size(); i++) {
            String key = keyOf(pieces.get(i));
            if (key.equals("-") || key.equals("to")) {
                boolean between = !out.isEmpty() && isQuantity(out.get(out.size() - 1)) && i + 1 < pieces.size()
                        && isQuantity(pieces.get(i + 1));
                if (between) {
                    out.add(new Text("-"));
                    continue;
                }
                if (key.equals("-")) {
                    continue;
                }
            }
            out.add(pieces.get(i));
        }
        return out;
    }

    private static boolean isQuantity(Piece piece) {
        return switch (piece) {
            case Num num -> true;
            case Decimal decimal -> true;
            case Clock clock -> true;
            case Text text -> text.key().matches("^[0-9$£€#].*") || text.key().startsWith("date:");
        };
    }

    private static String keyOf(Piece piece) {
        return piece instanceof Text text ? text.key() : "";
    }

    private static Token token(Piece piece) {
        return switch (piece) {
            case Text text ->
                    new Word(STANDALONE_MONTH_ABBREVIATIONS.contains(text.key()) ? MONTHS.get(text.key()) : text.key());
            case Num num -> new Word(Long.toString(num.value()));
            case Decimal decimal -> new Word(decimal.whole() + "." + decimal.fraction());
            case Clock clock -> new Time(clock.hour(), clock.minute(), clock.half());
        };
    }
}
