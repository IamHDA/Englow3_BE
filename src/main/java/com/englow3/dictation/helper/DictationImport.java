package com.englow3.dictation.helper;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.englow3.shared.error.BadRequestException;
import com.englow3.shared.storage.PipelineObjectKey;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

public final class DictationImport {

    static final int MAX_CLIPS = 500;

    private static final Pattern TRAILING_NUMBER = Pattern.compile("(\\d+)$");

    private static final Map<String, String> ACCENTS = Map.of("us", "US", "uk", "UK", "gb", "UK", "au", "Australian",
            "ca", "Canadian");

    private DictationImport() {
    }

    public record Segment(int orderNo, String text, Integer startMs, Integer endMs, String translationVi) {
    }

    public static final Set<String> TOPICS = Set.of("Daily Conversation", "Travel", "Work", "IELTS", "TOEIC", "News",
            "Academic English");
    static final String DEFAULT_TOPIC = "shadowing";

    public record Lesson(String slug, String title, String topic, String targetLevel, String audioObjectKey,
            int durationSeconds, List<Segment> segments) {
    }

    public record Rejection(int index, String clipId, String reason) {
    }

    public record Report(List<Lesson> lessons, List<Rejection> rejections) {

        public int acceptedCount() {
            return lessons.size();
        }

        public int rejectedCount() {
            return rejections.size();
        }

        public int sentenceCount() {
            return lessons.stream().mapToInt(lesson -> lesson.segments().size()).sum();
        }

        public boolean isEmpty() {
            return lessons.isEmpty();
        }
    }

    public static Report read(ObjectMapper objectMapper, String json) {
        // ------------- [1]. A batch with a clips array, within the size limit -------------
        JsonNode clips = parse(objectMapper, json).path("clips");
        if (!clips.isArray()) {
            throw new BadRequestException("DICTATION_IMPORT_NOT_A_BATCH",
                    "The file must be a shadowing batch with a clips array");
        }
        if (clips.size() > MAX_CLIPS) {
            throw new BadRequestException("DICTATION_IMPORT_TOO_LARGE",
                    "A file may hold at most %d clips; this one has %d".formatted(MAX_CLIPS, clips.size()));
        }

        // ------------- [2]. Each clip becomes a lesson or a rejection with its reason -------------
        List<Lesson> lessons = new ArrayList<>();
        List<Rejection> rejections = new ArrayList<>();

        for (int i = 0; i < clips.size(); i++) {
            JsonNode clip = clips.get(i);
            String clipId = text(clip, "clip_id");
            String reason = rejectionFor(clip, clipId);

            if (reason != null) {
                rejections.add(new Rejection(i + 1, clipId == null ? "" : clipId, reason));
                continue;
            }
            lessons.add(lessonFrom(clip, clipId));
        }

        return new Report(List.copyOf(lessons), List.copyOf(rejections));
    }

    private static String rejectionFor(JsonNode clip, String clipId) {
        if (!clip.isObject()) {
            return "Not a clip object";
        }
        if (clipId == null) {
            return "No clip id";
        }
        if (text(clip, "audio_url") == null) {
            return "No audio";
        }
        String topic = text(clip, "topic");
        if (topic != null && !TOPICS.contains(topic)) {
            return "Unknown topic: " + topic;
        }
        if (segments(clip).isEmpty()) {
            return "No segments";
        }
        return null;
    }

    private static Lesson lessonFrom(JsonNode clip, String clipId) {
        String topic = text(clip, "topic");
        return new Lesson(clipId, title(clip, clipId), topic == null ? DEFAULT_TOPIC : topic, text(clip, "cefr_level"),
                PipelineObjectKey.objectKey(text(clip, "audio_url")), ceilSeconds(clip.path("duration_ms").asInt(0)),
                segments(clip));
    }

    private static String title(JsonNode clip, String clipId) {
        String given = text(clip, "title");
        if (given != null) {
            return given.length() > 200 ? given.substring(0, 200) : given;
        }
        Matcher number = TRAILING_NUMBER.matcher(clipId);
        String name = number.find() ? "Listening " + number.group(1).replaceFirst("^0+(?=\\d)", "") : clipId;
        String accent = ACCENTS.get(String.valueOf(text(clip, "accent")).toLowerCase(Locale.ROOT));
        return accent == null ? name : name + " · " + accent + " accent";
    }

    private static List<Segment> segments(JsonNode clip) {
        // ------------- [1]. No segments array, no segments -------------
        JsonNode raw = clip.path("segments");
        if (!raw.isArray()) {
            return List.of();
        }

        // ------------- [2]. Keep segments with text and a valid time window, or none -------------
        List<Segment> segments = new ArrayList<>();
        for (JsonNode segment : raw) {
            String text = text(segment, "text");
            if (text == null) {
                continue;
            }
            Integer startMs = integer(segment, "start_ms");
            Integer endMs = integer(segment, "end_ms");
            if ((startMs == null) != (endMs == null) || (startMs != null && endMs <= startMs)) {
                continue;
            }
            segments.add(new Segment(segment.path("order").asInt(segments.size() + 1), text, startMs, endMs,
                    text(segment, "translation_vi")));
        }

        return List.copyOf(segments);
    }

    static int ceilSeconds(int milliseconds) {
        return milliseconds <= 0 ? 0 : (milliseconds + 999) / 1000;
    }

    private static Integer integer(JsonNode node, String field) {
        JsonNode value = node.path(field);
        return value.isIntegralNumber() ? value.asInt(0) : null;
    }

    private static String text(JsonNode node, String field) {
        String value = node.path(field).asString(null);
        return value == null || value.isBlank() ? null : value.strip();
    }

    private static JsonNode parse(ObjectMapper objectMapper, String json) {
        try {
            return objectMapper.readTree(json);
        } catch (JacksonException malformed) {
            throw new BadRequestException("DICTATION_IMPORT_UNREADABLE", "The file is not valid JSON");
        }
    }
}
