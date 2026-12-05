package com.englow3.exam.dto.response;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import org.junit.jupiter.api.Test;

import com.englow3.exam.dto.command.SubmitExamAttemptCommand.SubmittedAnswer;
import com.englow3.exam.dto.result.RecordingTicketResult;
import com.englow3.exam.dto.result.SectionSittingResult;
import com.englow3.exam.dto.result.SectionSittingResult.AnswerResult;
import com.englow3.exam.dto.result.SectionSittingResult.SectionState;
import com.englow3.exam.entity.AnswerGradingStatus;
import com.englow3.exam.entity.AttemptSectionStatus;
import com.englow3.exam.entity.ExamAttemptMode;
import com.englow3.exam.entity.ExamAttemptStatus;
import com.englow3.exam.entity.SectionType;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** The section screen of web and mobile reads these exact field names (packages/contracts, SectionSitting). */
class SectionSittingResponseTest {

    private final JsonMapper mapper = JsonMapper.builder()
            .disable(tools.jackson.databind.cfg.DateTimeFeature.WRITE_DATES_AS_TIMESTAMPS).build();

    private static Set<String> fieldsOf(JsonNode node) {
        return java.util.stream.StreamSupport
                .stream(java.util.Spliterators.spliteratorUnknownSize(node.propertyNames().iterator(), 0), false)
                .collect(java.util.stream.Collectors.toSet());
    }

    @Test
    void theSittingCarriesExactlyTheFieldsTheFrontendReads() {
        UUID question = UUID.randomUUID();
        Instant at = Instant.parse("2026-12-02T10:00:00Z");
        SectionSittingResult result = new SectionSittingResult(UUID.randomUUID(), UUID.randomUUID(), "Paper",
                ExamAttemptStatus.AWAITING_GRADES, true, ExamAttemptMode.PRACTICE, null, at, at.plusSeconds(3600), 4,
                List.of(new SubmittedAnswer(question, List.of(), null, question)),
                List.of(new SectionState(UUID.randomUUID(), SectionType.SPEAKING, AttemptSectionStatus.SUBMITTED, at,
                        at, at, new BigDecimal("5.5"), BigDecimal.TEN, new BigDecimal("6.0"), 3)),
                List.of(new AnswerResult(question, AnswerGradingStatus.AWAITING_MARKS, null, "https://url", "{}",
                        BigDecimal.ZERO)),
                null, true);

        JsonNode json = mapper.valueToTree(SectionSittingResponse.from(result));

        assertThat(fieldsOf(json)).containsExactlyInAnyOrder("attemptId", "examId", "title", "status", "sectioned",
                "mode", "timeLimitSeconds", "deadlineAt", "gradingDeadlineAt", "draftVersion", "draftAnswers",
                "sections", "answers", "overallBand", "estimated");
        assertThat(json.path("status").asString()).isEqualTo("AWAITING_GRADES");
        assertThat(json.path("mode").asString()).isEqualTo("PRACTICE");
        assertThat(json.path("timeLimitSeconds").isNull()).isTrue();
        assertThat(json.path("deadlineAt").asString()).isEqualTo("2026-12-02T10:00:00Z");
        assertThat(json.path("draftVersion").asInt()).isEqualTo(4);
        assertThat(json.path("overallBand").isNull()).isTrue();
        assertThat(fieldsOf(json.path("draftAnswers").get(0))).containsExactlyInAnyOrder("questionId",
                "selectedOptionIds", "textAnswer", "audioUploadId");
        JsonNode section = json.path("sections").get(0);
        assertThat(fieldsOf(section)).containsExactlyInAnyOrder("id", "type", "status", "startedAt", "expiresAt",
                "submittedAt", "rawScore", "maxRawScore", "band", "questionCount");
        assertThat(section.path("type").asString()).isEqualTo("SPEAKING");
        assertThat(section.path("band").decimalValue()).isEqualByComparingTo("6.0");
        JsonNode answer = json.path("answers").get(0);
        assertThat(fieldsOf(answer)).containsExactlyInAnyOrder("questionId", "gradingStatus", "textAnswer", "audioUrl",
                "report", "rawScore");
        assertThat(answer.path("gradingStatus").asString()).isEqualTo("AWAITING_MARKS");
    }

    @Test
    void theRecordingTicketCarriesExactlyTheFieldsTheFrontendReads() {
        UUID question = UUID.randomUUID();
        RecordingTicketResult result = new RecordingTicketResult(question, "https://upload", "audio/wav", 480_044, 120,
                Instant.parse("2026-12-02T10:05:00Z"));

        JsonNode json = mapper.valueToTree(RecordingTicketResponse.from(result));

        assertThat(fieldsOf(json)).containsExactlyInAnyOrder("uploadId", "uploadUrl", "contentType", "contentLength",
                "maximumSeconds", "expiresAt");
        assertThat(json.path("uploadId").asString()).isEqualTo(question.toString());
        assertThat(json.path("contentType").asString()).isEqualTo("audio/wav");
        assertThat(json.path("expiresAt").asString()).isEqualTo("2026-12-02T10:05:00Z");
    }
}
