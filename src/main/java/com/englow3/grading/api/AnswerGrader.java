package com.englow3.grading.api;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.UUID;

public interface AnswerGrader {

    void request(Request request);

    boolean canAfford(UUID userId, String skill, int answers);

    List<Grading> current(Collection<UUID> answerIds);

    record Request(UUID answerId, UUID submittedBy, UUID promptAuthorId, String skill, String promptSnapshot,
            String answerText, String audioObjectKey) {
    }

    record Grading(UUID answerId, int revision, String status, BigDecimal overall, String report, String transcript,
            Instant gradedAt) {
    }
}
