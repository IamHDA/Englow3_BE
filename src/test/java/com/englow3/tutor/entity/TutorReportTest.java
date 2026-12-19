package com.englow3.tutor.entity;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.UUID;

import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

/** A learner's report that a tutor answer is wrong, as the review queue receives it. */
class TutorReportTest {

    private static final UUID REPORTER_ID = UUID.randomUUID();

    private static TutorMessage answeredReply() {
        TutorMessage message = TutorMessage.awaitingReply(UUID.randomUUID(), 2);
        message.answer("A gerund is a verb used as a noun.", "gpt-4o-mini", "tutor-chat-v1", 120, 40, Instant.now());
        return message;
    }

    @Nested
    class Opening {

        @Test
        void keepsTheLearnersReasonInTheirOwnWords() {
            TutorReport report = TutorReport.opened(answeredReply(), "What is a gerund?", REPORTER_ID,
                    "  That rule is wrong.  ");

            assertThat(report.getLearnerNote()).isEqualTo("That rule is wrong.");
        }

        /** A learner who can see the answer is wrong should not have to explain why in order to say so. */
        @Test
        void acceptsAReportWithNoNote() {
            TutorReport report = TutorReport.opened(answeredReply(), "What is a gerund?", REPORTER_ID, null);

            assertThat(report.getLearnerNote()).isNull();
        }

        @Test
        void treatsABlankNoteAsNoNote() {
            TutorReport report = TutorReport.opened(answeredReply(), "What is a gerund?", REPORTER_ID, "   ");

            assertThat(report.getLearnerNote()).isNull();
        }

        /**
         * The reviewer judges the answer as the learner saw it, so it is copied before any regeneration replaces it.
         */
        @Test
        void snapshotsTheAnswerAndRevisionBeingReported() {
            TutorMessage answer = answeredReply();

            TutorReport report = TutorReport.opened(answer, "What is a gerund?", REPORTER_ID, null);

            assertThat(report.getMessageId()).isEqualTo(answer.getId());
            assertThat(report.getRevision()).isEqualTo(answer.getRevision());
            assertThat(report.getAnswerSnapshot()).isEqualTo("A gerund is a verb used as a noun.");
            assertThat(report.getQuestionSnapshot()).isEqualTo("What is a gerund?");
            assertThat(report.getStatus()).isEqualTo("OPEN");
        }
    }
}
