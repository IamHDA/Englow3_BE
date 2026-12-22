package com.englow3.grading.api;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.UUID;

public interface AnswerGrader {

    void request(Request request);

    List<Grading> current(Collection<UUID> answerIds);

    record Request(UUID answerId, UUID submittedBy, UUID promptAuthorId, String skill, String promptSnapshot,
            String answerText, String audioObjectKey, boolean aiFinal) {

        /** An answer whose AI mark waits for a teacher whenever the school asks for that. */
        public Request(UUID answerId, UUID submittedBy, UUID promptAuthorId, String skill, String promptSnapshot,
                String answerText, String audioObjectKey) {
            this(answerId, submittedBy, promptAuthorId, skill, promptSnapshot, answerText, audioObjectKey, false);
        }
    }

    record Grading(UUID answerId, int revision, String status, BigDecimal overall, String report, String transcript,
            Instant gradedAt) {
    }
}
