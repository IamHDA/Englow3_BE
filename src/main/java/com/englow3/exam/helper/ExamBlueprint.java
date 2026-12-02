package com.englow3.exam.helper;

import java.math.BigDecimal;
import java.util.*;
import java.util.stream.Collectors;
import com.englow3.exam.query.ExamBlueprintQuery.Part;
import com.englow3.exam.entity.*;
import com.englow3.shared.error.ConflictException;

public final class ExamBlueprint {
    private ExamBlueprint() {
    }

    /**
     * Listening and Reading are checked part by part. Writing and Speaking sections may follow (an IELTS paper with all
     * four skills): they add no part to the Listening and Reading count, and their section clocks are part of the
     * paper's duration, which is then the sum of its sections' clocks - for a paper of two sections the same as before.
     * An IELTS paper's Writing and Speaking sections have their own rules, told apart by the questions' task types.
     */
    public static void validate(CertificateType certificate, int duration, List<Part> parts) {
        if (certificate != CertificateType.IELTS && certificate != CertificateType.TOEIC)
            return;
        var listening = parts.stream().filter(p -> "LISTENING".equals(p.skill())).toList();
        var reading = parts.stream().filter(p -> "READING".equals(p.skill())).toList();
        long productive = parts.stream().filter(p -> "WRITING".equals(p.skill()) || "SPEAKING".equals(p.skill()))
                .count();
        if (listening.size() != 4 || reading.size() != 3 || parts.size() - productive != 7
                || listening.stream().map(Part::sectionId).distinct().count() != 1
                || reading.stream().map(Part::sectionId).distinct().count() != 1
                || listening.stream().anyMatch(p -> !p.audio() || p.questions() == 0)
                || reading.stream()
                        .anyMatch(p -> (!p.text() && (certificate == CertificateType.IELTS || p.orderNo() != 5))
                                || p.questions() == 0)
                || (certificate == CertificateType.TOEIC && parts.stream().anyMatch(p -> !p.choicesOnly())))
            invalid();
        int[] expected = certificate == CertificateType.IELTS ? new int[] { 10, 10, 10, 10 }
                : new int[] { 6, 25, 39, 30 };
        for (int i = 0; i < 4; i++) {
            var p = listening.get(i);
            if (p.orderNo() != i + 1 || (certificate == CertificateType.IELTS
                    && p.marks().compareTo(BigDecimal.valueOf(expected[i])) != 0))
                invalid();
            if (certificate == CertificateType.TOEIC && p.questions() != expected[i])
                invalid();
        }
        int total = certificate == CertificateType.IELTS ? 40 : 100;
        if (certificate == CertificateType.IELTS && reading.stream().map(Part::marks)
                .reduce(BigDecimal.ZERO, BigDecimal::add).compareTo(BigDecimal.valueOf(total)) != 0)
            invalid();
        for (int i = 0; i < 3; i++) {
            var p = reading.get(i);
            if (p.orderNo() != (certificate == CertificateType.IELTS ? i + 1 : i + 5))
                invalid();
            if (certificate == CertificateType.TOEIC && p.questions() != new int[] { 30, 16, 54 }[i])
                invalid();
        }
        if (certificate == CertificateType.IELTS)
            validateProductive(parts);
        int l = listening.get(0).seconds(), r = reading.get(0).seconds();
        int timed = parts.stream().collect(Collectors.toMap(Part::sectionId, Part::seconds, (first, again) -> first))
                .values().stream().mapToInt(Integer::intValue).sum();
        if (r != (certificate == CertificateType.IELTS ? 3600 : 4500)
                || (certificate == CertificateType.IELTS ? (l < 1800 || l > 2400) : l != 2700) || duration != timed)
            invalid();
    }

    /** Writing: 60 minutes, one Task 1 and one Task 2. Speaking: 11-14 minutes, every part at least once. */
    private static void validateProductive(List<Part> parts) {
        var writing = parts.stream().filter(p -> "WRITING".equals(p.skill())).toList();
        var speaking = parts.stream().filter(p -> "SPEAKING".equals(p.skill())).toList();
        if (writing.stream().map(Part::sectionId).distinct().count() > 1
                || speaking.stream().map(Part::sectionId).distinct().count() > 1)
            invalid("An IELTS mock has at most one Writing and one Speaking section");
        if (!writing.isEmpty()) {
            var tasks = taskTypes(writing);
            if (writing.get(0).seconds() != 3600)
                invalid("An IELTS Writing section must run exactly 60 minutes (time_limit_seconds 3600)");
            if (Collections.frequency(tasks, "TASK_1") != 1 || Collections.frequency(tasks, "TASK_2") != 1)
                invalid("An IELTS Writing section needs exactly one TASK_1 and one TASK_2 question");
        }
        if (!speaking.isEmpty()) {
            var tasks = taskTypes(speaking);
            int seconds = speaking.get(0).seconds();
            if (seconds < 660 || seconds > 840)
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
