package com.englow3.exam.helper;

import java.math.BigDecimal;
import java.util.*;
import java.util.stream.Collectors;
import com.englow3.exam.query.ExamBlueprintQuery.Part;
import com.englow3.exam.entity.*;
import com.englow3.shared.error.ConflictException;

public final class ExamBlueprint {
    private static final int IELTS_LISTENING_MIN_SECONDS = 1800;
    private static final int IELTS_LISTENING_MAX_SECONDS = 2400;
    private static final int IELTS_READING_SECONDS = 3600;
    private static final int IELTS_WRITING_SECONDS = 3600;
    private static final int IELTS_SPEAKING_MIN_SECONDS = 660;
    private static final int IELTS_SPEAKING_MAX_SECONDS = 840;
    private static final int TOEIC_LISTENING_SECONDS = 2700;
    private static final int TOEIC_READING_SECONDS = 4500;

    private ExamBlueprint() {
    }

    public static void validate(CertificateType certificate, int duration, List<Part> parts) {
        // ------------- [1]. Only IELTS and TOEIC papers have a fixed shape -------------
        if (certificate != CertificateType.IELTS && certificate != CertificateType.TOEIC)
            return;
        // ------------- [2]. Four Listening and three Reading parts, with media and questions -------------
        var listening = parts.stream().filter(p -> "LISTENING".equals(p.skill())).toList();
        var reading = parts.stream().filter(p -> "READING".equals(p.skill())).toList();
        long productive = parts.stream().filter(p -> "WRITING".equals(p.skill()) || "SPEAKING".equals(p.skill()))
                .count();
        if (listening.size() != 4 || reading.size() != 3 || parts.size() - productive != 7
                || listening.stream().map(Part::sectionId).distinct().count() != 1
                || reading.stream().map(Part::sectionId).distinct().count() != 1
                || listening.stream().anyMatch(p -> !p.allHaveAudio() || p.questionCount() == 0)
                || reading.stream()
                        .anyMatch(p -> (!p.allHaveText() && (certificate == CertificateType.IELTS || p.orderNo() != 5))
                                || p.questionCount() == 0)
                || (certificate == CertificateType.TOEIC && parts.stream().anyMatch(p -> !p.choicesOnly())))
            invalid();
        // ------------- [3]. Listening parts in order, with IELTS scores or TOEIC question counts -------------
        int[] expected = certificate == CertificateType.IELTS ? new int[] { 10, 10, 10, 10 }
                : new int[] { 6, 25, 39, 30 };
        for (int i = 0; i < 4; i++) {
            var p = listening.get(i);
            if (p.orderNo() != i + 1 || (certificate == CertificateType.IELTS
                    && p.maxRawScore().compareTo(BigDecimal.valueOf(expected[i])) != 0))
                invalid();
            if (certificate == CertificateType.TOEIC && p.questionCount() != expected[i])
                invalid();
        }
        // ------------- [4]. Reading parts in order, with the format's scores or question counts -------------
        int total = certificate == CertificateType.IELTS ? 40 : 100;
        if (certificate == CertificateType.IELTS && reading.stream().map(Part::maxRawScore)
                .reduce(BigDecimal.ZERO, BigDecimal::add).compareTo(BigDecimal.valueOf(total)) != 0)
            invalid();
        for (int i = 0; i < 3; i++) {
            var p = reading.get(i);
            if (p.orderNo() != (certificate == CertificateType.IELTS ? i + 1 : i + 5))
                invalid();
            if (certificate == CertificateType.TOEIC && p.questionCount() != new int[] { 30, 16, 54 }[i])
                invalid();
        }
        // ------------- [5]. IELTS Writing and Speaking sections, when present -------------
        if (certificate == CertificateType.IELTS)
            validateProductive(parts);
        // ------------- [6]. Section times match the format and add up to the paper's duration -------------
        int listeningSeconds = listening.get(0).timeLimitSeconds();
        int readingSeconds = reading.get(0).timeLimitSeconds();
        int timed = parts.stream()
                .collect(Collectors.toMap(Part::sectionId, Part::timeLimitSeconds, (first, again) -> first)).values()
                .stream().mapToInt(Integer::intValue).sum();
        boolean listeningFits = certificate == CertificateType.IELTS
                ? listeningSeconds >= IELTS_LISTENING_MIN_SECONDS && listeningSeconds <= IELTS_LISTENING_MAX_SECONDS
                : listeningSeconds == TOEIC_LISTENING_SECONDS;
        int readingLimit = certificate == CertificateType.IELTS ? IELTS_READING_SECONDS : TOEIC_READING_SECONDS;
        if (readingSeconds != readingLimit || !listeningFits || duration != timed)
            invalid();
    }

    private static void validateProductive(List<Part> parts) {
        // ------------- [1]. At most one Writing and one Speaking section -------------
        var writing = parts.stream().filter(p -> "WRITING".equals(p.skill())).toList();
        var speaking = parts.stream().filter(p -> "SPEAKING".equals(p.skill())).toList();
        if (writing.stream().map(Part::sectionId).distinct().count() > 1
                || speaking.stream().map(Part::sectionId).distinct().count() > 1)
            invalid("An IELTS mock has at most one Writing and one Speaking section");
        // ------------- [2]. Writing: 60 minutes, one TASK_1 and one TASK_2 -------------
        if (!writing.isEmpty()) {
            var tasks = taskTypes(writing);
            if (writing.get(0).timeLimitSeconds() != IELTS_WRITING_SECONDS)
                invalid("An IELTS Writing section must run exactly 60 minutes (time_limit_seconds 3600)");
            if (Collections.frequency(tasks, "TASK_1") != 1 || Collections.frequency(tasks, "TASK_2") != 1)
                invalid("An IELTS Writing section needs exactly one TASK_1 and one TASK_2 question");
        }
        // ------------- [3]. Speaking: 11 to 14 minutes, all three parts -------------
        if (!speaking.isEmpty()) {
            var tasks = taskTypes(speaking);
            int seconds = speaking.get(0).timeLimitSeconds();
            if (seconds < IELTS_SPEAKING_MIN_SECONDS || seconds > IELTS_SPEAKING_MAX_SECONDS)
                invalid("An IELTS Speaking section must run 11 to 14 minutes (time_limit_seconds 660 to 840)");
            if (!tasks.containsAll(List.of("PART_1", "PART_2", "PART_3")))
                invalid("An IELTS Speaking section needs at least one PART_1, one PART_2 and one PART_3 question");
        }
    }

    private static List<String> taskTypes(List<Part> section) {
        return section.stream().flatMap(p -> p.taskTypes().stream()).toList();
    }

    private static void invalid() {
        invalid("Check the mock's section/part counts, marks, passages, audio and section time limits");
    }

    private static void invalid(String message) {
        throw new ConflictException("EXAM_BLUEPRINT_INVALID", message);
    }
}
