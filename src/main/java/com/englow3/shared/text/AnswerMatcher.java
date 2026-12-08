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

public final class AnswerMatcher {

    private sealed interface Token permits Word, Time {

        boolean accepts(Token given);
    }

    private record Word(String key) implements Token {

        @Override
        public boolean accepts(Token given) {
            return equals(given);
        }
    }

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

    private sealed interface Piece permits Text, Num, Decimal, Clock {
    }

    private record Text(String key) implements Piece {
    }

    private record Num(long value, boolean spelled) implements Piece {
    }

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

    private static List<Piece> pieces(String text) {
        // ------------- [1]. Nothing to read -------------
        List<Piece> pieces = new ArrayList<>();
        if (text == null) {
            return pieces;
        }
        // ------------- [2]. Unify quotes and dashes, split numbers from attached markers, collapse spaces
        // -------------
        String s = text.toLowerCase(Locale.ROOT).replaceAll("[‘’‚‛′`´]", "'").replaceAll("[“”„‟″]", "\"")
                .replaceAll("[‐‑‒–—―−]", "-");
        s = DOTTED_MARKER.matcher(s).replaceAll(" $1m ");
        s = ATTACHED_MARKER.matcher(s).replaceAll("$1 $2");
        s = stripEdges(s.replaceAll("[\\s\\p{Z}]+", " ").strip());
        // ------------- [3]. Drop quotes around the whole answer -------------
        while (s.length() >= 2 && s.startsWith("'") && s.endsWith("'")) {
            s = stripEdges(s.substring(1, s.length() - 1)).strip();
        }
        // ------------- [4]. Read each word -------------
        if (s.isEmpty()) {
            return pieces;
        }
        for (String raw : s.split(" ")) {
            readWord(raw, pieces);
        }
        return pieces;
    }

    private static void readWord(String raw, List<Piece> pieces) {
        // ------------- [1]. A lone dash, or bare symbols, stay as they are -------------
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
        // ------------- [2]. A leading dash is kept with its word -------------
        if (word.startsWith("-")) {
            pieces.add(new Text(word));
            return;
        }
        // ------------- [3]. Split at dashes; keep the dash between two numbers or times as a range marker
        // -------------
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
        // ------------- [1]. Trim edges and surrounding quotes -------------
        String part = stripEdges(raw);
        if (part.length() >= 2 && part.startsWith("'") && part.endsWith("'")) {
            part = stripEdges(part.substring(1, part.length() - 1));
        }
        if (part.isEmpty()) {
            return;
        }
        // ------------- [2]. Percent, o'clock, times, money, ordinals, fractions and numbers get their own pieces
        // -------------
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
            // ------------- [3]. Anything else is plain text -------------
            pieces.add(new Text(part));
        }
    }

    private static String stripEdges(String text) {
        return TRAILING_EDGE.matcher(LEADING_EDGE.matcher(text).replaceAll("")).replaceAll("");
    }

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

    private static String amount(String symbol, String whole, String fraction) {
        BigDecimal value = new BigDecimal(whole.replace(",", "") + (fraction == null ? "" : "." + fraction));
        return symbol + value.stripTrailingZeros().toPlainString();
    }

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
        return Optional.of(new Clock(h, m, hour.length() == 2 && hour.startsWith("0") ? Half.AM : Half.ANY));
    }

    private static List<Piece> numberWords(List<Piece> pieces) {
        // ------------- [1]. Find each run of number words from left to right -------------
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
            // ------------- [2]. Replace it by one number, or an ordinal -------------
            NumberWords.Run r = run.get();
            out.add(r.ordinal() ? new Text("#" + r.value()) : new Num(r.value(), true));
            i = r.end();
        }
        return out;
    }

    private static List<Piece> money(List<Piece> pieces) {
        List<Piece> out = new ArrayList<>();
        int i = 0;
        while (i < pieces.size()) {
            Piece piece = pieces.get(i);
            Piece next = i + 1 < pieces.size() ? pieces.get(i + 1) : null;
            // ------------- [1]. "5 dollars" and "$5" read the same -------------
            if (isAmount(piece) && next instanceof Text unit && CURRENCY_WORDS.containsKey(unit.key())) {
                out.add(new Text(amountOf(CURRENCY_WORDS.get(unit.key()), piece)));
                i += 2;
            } else if (piece instanceof Text symbol && CURRENCY_SYMBOLS.contains(symbol.key()) && isAmount(next)) {
                out.add(new Text(amountOf(symbol.key(), next)));
                i += 2;
            } else if (keyOf(piece).equals("per") && next != null && keyOf(next).equals("cent")) {
                // ------------- [2]. "per cent" is one word -------------
                out.add(new Text("percent"));
                i += 2;
            } else {
                // ------------- [3]. Anything else passes through -------------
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

    private static List<Piece> times(List<Piece> pieces) {
        List<Piece> out = new ArrayList<>();
        int i = 0;
        while (i < pieces.size()) {
            Piece piece = pieces.get(i);
            String key = piece instanceof Text text ? text.key() : "";
            // ------------- [1]. "half past three", "a quarter to four" -------------
            int skip = key.equals("a") && i + 1 < pieces.size() && keyOf(pieces.get(i + 1)).equals("quarter") ? 1 : 0;
            Optional<Clock> phrase = pastOrTo(pieces, i + skip);
            if (phrase.isPresent()) {
                out.add(phrase.get());
                i += skip + 3;
                continue;
            }
            // ------------- [2]. "seven thirty" -------------
            Piece next = i + 1 < pieces.size() ? pieces.get(i + 1) : null;
            if (piece instanceof Num hour && hour.spelled() && hour.value() >= 1 && hour.value() <= 23
                    && next instanceof Num minute && minute.spelled() && minute.value() >= 10 && minute.value() <= 59) {
                out.add(clock(Long.toString(hour.value()), Long.toString(minute.value())).orElseThrow());
                i += 2;
                continue;
            }
            // ------------- [3]. "five o'clock" -------------
            if (piece instanceof Num hour && hour.value() >= 1 && hour.value() <= 12 && keyOf(next).equals("oclock")) {
                out.add(new Clock((int) hour.value(), 0, Half.ANY));
                i += 2;
                continue;
            }
            // ------------- [4]. "7.30" -------------
            if (piece instanceof Decimal decimal && decimal.fraction().length() == 2 && decimal.whole().length() <= 2) {
                Optional<Clock> clock = clock(decimal.whole(), decimal.fraction());
                if (clock.isPresent()) {
                    out.add(clock.get());
                    i++;
                    continue;
                }
            }
            // ------------- [5]. "am" or "pm" marks the time before it -------------
            if ((key.equals("am") || key.equals("pm")) && !out.isEmpty()) {
                Optional<Piece> marked = mark(out.get(out.size() - 1), key.equals("am") ? Half.AM : Half.PM);
                if (marked.isPresent()) {
                    out.set(out.size() - 1, marked.get());
                    i++;
                    continue;
                }
            }
            // ------------- [6]. A redundant "o'clock" after a time -------------
            if (key.equals("oclock") && !out.isEmpty() && out.get(out.size() - 1) instanceof Clock) {
                i++;
                continue;
            }
            // ------------- [7]. Anything else passes through -------------
            out.add(piece);
            i++;
        }
        return out;
    }

    private static Optional<Clock> pastOrTo(List<Piece> pieces, int i) {
        // ------------- [1]. "half" or "quarter", then "past" or "to", then an hour -------------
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
        // ------------- [2]. As hours and minutes; "quarter to" counts back from the next hour -------------
        int h = (int) hour.value();
        int minutes = key.equals("half") ? 30 : past ? 15 : 45;
        return Optional.of(new Clock(past ? h : (h == 1 ? 12 : h - 1), minutes, Half.ANY));
    }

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

    private static List<Piece> dates(List<Piece> pieces) {
        List<Piece> out = new ArrayList<>();
        int i = 0;
        while (i < pieces.size()) {
            // ------------- [1]. "(the) 5th (of) May" -------------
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
            // ------------- [2]. "May (the) 5th" -------------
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
            // ------------- [3]. Anything else passes through -------------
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

    private static List<Piece> fractions(List<Piece> pieces) {
        List<Piece> out = new ArrayList<>();
        int i = 0;
        while (i < pieces.size()) {
            Piece piece = pieces.get(i);
            // ------------- [1]. "three quarters", "a half" -------------
            Integer denominator = i + 1 < pieces.size() ? DENOMINATORS.get(keyOf(pieces.get(i + 1))) : null;
            long numerator = piece instanceof Num num && num.value() >= 1 && num.value() <= 9 ? num.value()
                    : keyOf(piece).equals("a") ? 1 : 0;
            if (denominator != null && numerator > 0) {
                out.add(new Text(numerator + "/" + denominator));
                i += 2;
                continue;
            }
            // ------------- [2]. Anything else passes through -------------
            out.add(piece);
            i++;
        }
        return out;
    }

    private static List<Piece> ranges(List<Piece> pieces) {
        List<Piece> out = new ArrayList<>();
        for (int i = 0; i < pieces.size(); i++) {
            String key = keyOf(pieces.get(i));
            // ------------- [1]. "-" or "to" between two quantities is a range -------------
            if (key.equals("-") || key.equals("to")) {
                boolean between = !out.isEmpty() && isQuantity(out.get(out.size() - 1)) && i + 1 < pieces.size()
                        && isQuantity(pieces.get(i + 1));
                if (between) {
                    out.add(new Text("-"));
                    continue;
                }
                // ------------- [2]. A stray dash is dropped -------------
                if (key.equals("-")) {
                    continue;
                }
            }
            // ------------- [3]. Anything else passes through -------------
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
