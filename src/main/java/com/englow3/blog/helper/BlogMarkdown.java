package com.englow3.blog.helper;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class BlogMarkdown {

    public static final int EXCERPT_LENGTH = 200;

    private static final String ELLIPSIS = "…";
    private static final String HEX = "[0-9a-fA-F]";

    private static final Pattern IMAGE_REFERENCE = Pattern
            .compile("blog-image:(" + HEX + "{8}-" + HEX + "{4}-" + HEX + "{4}-" + HEX + "{4}-" + HEX + "{12})");

    private static final Pattern IMAGE = Pattern.compile("!\\[[^\\]\\n]*\\]?(?:\\([^)\\n]*\\)?)?");

    private static final Pattern LINK = Pattern.compile("\\[([^\\[\\]\\n]*)\\]\\([^)\\n]*\\)?");

    private static final Pattern OPEN_LINK_AT_END = Pattern.compile("\\[([^\\[\\]\\n]*)$");

    private static final Pattern IMAGE_FRAGMENT = Pattern.compile("blog-image:(?:(?!blog-image:)[0-9a-fA-F-])*");

    private static final Pattern HEADING_MARK = Pattern.compile("(?m)^[ \\t]{0,3}#{1,6}[ \\t]+");
    private static final Pattern QUOTE_MARK = Pattern.compile("(?m)^[ \\t]*>+[ \\t]?");

    private static final Pattern EMPHASIS_UNDERSCORE = Pattern.compile("(?<![\\p{L}\\p{N}])_+|_+(?![\\p{L}\\p{N}])");

    private static final Pattern INLINE_MARKS = Pattern.compile("[*`]+|~~");
    private static final Pattern WHITESPACE = Pattern.compile("\\s+", Pattern.UNICODE_CHARACTER_CLASS);

    private BlogMarkdown() {
    }

    public static List<UUID> imageReferences(String body) {
        if (body == null) {
            return List.of();
        }
        Set<UUID> ids = new LinkedHashSet<>();
        Matcher matcher = IMAGE_REFERENCE.matcher(body);
        while (matcher.find()) {
            ids.add(UUID.fromString(matcher.group(1)));
        }
        return List.copyOf(ids);
    }

    public static String excerpt(String body) {
        if (body == null) {
            return "";
        }
        String text = IMAGE.matcher(body).replaceAll("");
        text = LINK.matcher(text).replaceAll("$1");
        text = OPEN_LINK_AT_END.matcher(text).replaceAll("$1");
        text = IMAGE_FRAGMENT.matcher(text).replaceAll("");
        text = HEADING_MARK.matcher(text).replaceAll("");
        text = QUOTE_MARK.matcher(text).replaceAll("");
        text = EMPHASIS_UNDERSCORE.matcher(text).replaceAll("");
        text = INLINE_MARKS.matcher(text).replaceAll("");
        text = WHITESPACE.matcher(text).replaceAll(" ").strip();
        return cut(text);
    }

    private static String cut(String text) {
        // ------------- [1]. Short enough already -------------
        if (text.length() <= EXCERPT_LENGTH) {
            return text;
        }
        // ------------- [2]. Cut at the last space before the limit, never inside an emoji -------------
        int limit = EXCERPT_LENGTH - ELLIPSIS.length();
        int end = limit;
        if (!Character.isWhitespace(text.charAt(limit))) {
            int lastSpace = text.lastIndexOf(' ', limit);
            if (lastSpace > 0) {
                end = lastSpace;
            } else if (Character.isHighSurrogate(text.charAt(end - 1))) {
                end--;
            }
        }
        // ------------- [3]. Close with the ellipsis -------------
        return text.substring(0, end).stripTrailing() + ELLIPSIS;
    }
}
