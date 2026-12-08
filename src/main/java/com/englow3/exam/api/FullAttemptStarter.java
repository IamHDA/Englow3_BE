package com.englow3.exam.api;

import java.util.UUID;

public interface FullAttemptStarter {

    record Started(UUID attemptId, UUID examId, boolean resumed) {
    }

    Started start(UUID examId);
}
