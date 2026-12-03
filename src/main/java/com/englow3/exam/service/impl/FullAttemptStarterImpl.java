package com.englow3.exam.service.impl;

import java.util.UUID;

import org.springframework.stereotype.Service;

import com.englow3.exam.api.FullAttemptStarter;
import com.englow3.exam.dto.result.ExamAttemptResult;
import com.englow3.exam.service.ExamAttemptService;

import lombok.RequiredArgsConstructor;

@Service
@RequiredArgsConstructor
public class FullAttemptStarterImpl implements FullAttemptStarter {

    private final ExamAttemptService attemptService;

    @Override
    public Started start(UUID examId) {
        ExamAttemptResult attempt = attemptService.start(examId);
        return new Started(attempt.id(), attempt.examId(), attempt.resumed());
    }
}
