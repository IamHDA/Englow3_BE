package com.englow3.dictation.helper;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.englow3.shared.text.NumberWords;

public final class DictationTokenizer {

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

    private static final Map<String, String> CURRENCY = Map.of("$", "dollar", "£", "pound", "€", "euro");

    private DictationTokenizer() {
    }

    public static List<Token> tokens(String text) {
        List<Piece> pieces = pieces(text);
        return phrases(numbers(pieces));
    }

    public static List<String> keys(String text) {
        return tokens(text).stream().map(Token::key).toList();
    }

    private record Piece(String key, Long value, int from, int to) {

        static Piece word(String key, int index) {
            return new Piece(key, null, index, index);
        }

        static Piece number(long value, int from, int to) {
            return new Piece(Long.toString(value), value, from, to);
        }
    }

    private static List<Piece> pieces(String text) {
        // ------------- [1]. Nothing to read -------------
        List<Piece> pieces = new ArrayList<>();
        if (text == null) {
            return pieces;
        }
        // ------------- [2]. Each spoken word, split at dashes; punctuation alone is skipped -------------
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
        // ------------- [1]. Times, money, percentages, ordinals and numbers become number pieces -------------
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
            // ------------- [2]. Anything else is a plain word -------------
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

    private static List<Piece> numbers(List<Piece> pieces) {
        // ------------- [1]. Find each run of number words ("twenty one") from left to right -------------
        List<String> keys = pieces.stream().map(Piece::key).toList();
        List<Piece> out = new ArrayList<>();
        int i = 0;
        while (i < pieces.size()) {
            Piece start = pieces.get(i);
            Optional<NumberWords.Run> run = NumberWords.read(keys, i);
            if (run.isEmpty()) {
                out.add(start);
                i++;
                continue;
            }
            // ------------- [2]. Replace the run by one number piece covering the same words -------------
            long number = run.get().value();
            int to = pieces.get(run.get().end() - 1).to();
            out.add(run.get().ordinal() ? new Piece("#" + number, null, start.from(), to)
                    : Piece.number(number, start.from(), to));
            i = run.get().end();
        }
        return out;
    }

    private static List<Token> phrases(List<Piece> pieces) {
        List<Piece> out = new ArrayList<>();
        int i = 0;
        while (i < pieces.size()) {
            Piece piece = pieces.get(i);
            String key = piece.key();
            // ------------- [1]. "half past three", "quarter to four": an hour and minutes -------------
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
            // ------------- [2]. "o'clock", "am", "pm" join the number before them -------------
            if ((key.equals("oclock") || key.equals("am") || key.equals("pm")) && !out.isEmpty()) {
                Piece previous = out.get(out.size() - 1);
                if (previous.value() != null && previous.value() < 60) {
                    out.set(out.size() - 1, new Piece(previous.key(), previous.value(), previous.from(), piece.to()));
                    i++;
                    continue;
                }
            }
            // ------------- [3]. "per cent" is one word -------------
            if (key.equals("per") && i + 1 < pieces.size() && pieces.get(i + 1).key().equals("cent")) {
                out.add(new Piece("percent", null, piece.from(), pieces.get(i + 1).to()));
                i += 2;
                continue;
            }
            out.add(piece);
            i++;
        }
        // ------------- [4]. Pieces become tokens -------------
        return out.stream().map(p -> new Token(p.key(), p.from(), p.to())).toList();
    }
}
