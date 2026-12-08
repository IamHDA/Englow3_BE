package com.englow3.exam.dto.command;

import java.util.Set;
import java.util.UUID;

import com.englow3.exam.entity.ExamAttemptMode;

public record StartExamAttemptCommand(UUID examId, ExamAttemptMode mode, Set<UUID> partIds, Integer timeLimitMinutes,
        OpenAttempt onOpen) {

    public enum OpenAttempt {
        RESUME, REPLACE
    }

    public static StartExamAttemptCommand full(UUID examId) {
        return new StartExamAttemptCommand(examId, ExamAttemptMode.FULL, Set.of(), null, null);
    }
}
