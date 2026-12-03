package com.englow3.exam.helper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.Test;

import com.englow3.exam.dto.command.SubmitExamAttemptCommand.SubmittedAnswer;
import com.englow3.exam.entity.QuestionType;
import com.englow3.exam.entity.SectionType;
import com.englow3.exam.query.ExamGradingQuery.GradingQuestion;
import com.englow3.shared.error.BadRequestException;
import com.englow3.shared.error.DomainException;

class SubmissionGraderTest {

    private static GradingQuestion question(QuestionType type, SectionType sectionType) {
        return new GradingQuestion(UUID.randomUUID(), type, BigDecimal.ONE, null, List.of(), UUID.randomUUID(),
                sectionType, List.of(), "Prompt", null, null, null);
    }

    private static Map<UUID, GradingQuestion> only(GradingQuestion question) {
        return Map.of(question.id(), question);
    }

    private static String codeOf(Throwable thrown) {
        return ((DomainException) thrown).getCode();
    }

    @Test
    void aWrittenResponseTakesTextOfAnyLength() {
        GradingQuestion essay = question(QuestionType.WRITTEN_RESPONSE, SectionType.WRITING);

        assertThatCode(() -> SubmissionGrader
                .validate(List.of(new SubmittedAnswer(essay.id(), List.of(), "word ".repeat(2000))), only(essay)))
                        .doesNotThrowAnyException();
    }

    @Test
    void aWrittenResponseTakesNoOption() {
        GradingQuestion essay = question(QuestionType.WRITTEN_RESPONSE, SectionType.WRITING);

        assertThatThrownBy(() -> SubmissionGrader.validate(
                List.of(new SubmittedAnswer(essay.id(), List.of(UUID.randomUUID()), "An essay")), only(essay)))
                        .isInstanceOf(BadRequestException.class)
                        .satisfies(thrown -> assertThat(codeOf(thrown)).isEqualTo("OPTION_NOT_IN_QUESTION"));
    }

    @Test
    void aSpokenResponseMayNameItsOwnQuestionAsItsUpload() {
        GradingQuestion talk = question(QuestionType.SPOKEN_RESPONSE, SectionType.SPEAKING);

        assertThatCode(() -> SubmissionGrader
                .validate(List.of(new SubmittedAnswer(talk.id(), List.of(), null, talk.id())), only(talk)))
                        .doesNotThrowAnyException();
    }

    @Test
    void anUploadIdThatIsNotTheQuestionsOwnIdIsRefused() {
        GradingQuestion talk = question(QuestionType.SPOKEN_RESPONSE, SectionType.SPEAKING);

        assertThatThrownBy(() -> SubmissionGrader
                .validate(List.of(new SubmittedAnswer(talk.id(), List.of(), null, UUID.randomUUID())), only(talk)))
                        .isInstanceOf(BadRequestException.class)
                        .satisfies(thrown -> assertThat(codeOf(thrown)).isEqualTo("AUDIO_UPLOAD_INVALID"));
    }

    @Test
    void anUploadIdOnAQuestionThatIsNotSpokenIsRefused() {
        GradingQuestion essay = question(QuestionType.WRITTEN_RESPONSE, SectionType.WRITING);

        assertThatThrownBy(() -> SubmissionGrader
                .validate(List.of(new SubmittedAnswer(essay.id(), List.of(), "Text", essay.id())), only(essay)))
                        .isInstanceOf(BadRequestException.class)
                        .satisfies(thrown -> assertThat(codeOf(thrown)).isEqualTo("AUDIO_UPLOAD_INVALID"));
    }

    @Test
    void aSpokenResponseTakesNoText() {
        GradingQuestion talk = question(QuestionType.SPOKEN_RESPONSE, SectionType.SPEAKING);

        assertThatThrownBy(() -> SubmissionGrader.validate(List.of(new SubmittedAnswer(talk.id(), List.of(), "Typed")),
                only(talk))).isInstanceOf(BadRequestException.class)
                        .satisfies(thrown -> assertThat(codeOf(thrown)).isEqualTo("TEXT_ANSWER_NOT_ACCEPTED"));
    }

    @Test
    void aSpokenResponseListedWithNothingElseIsAccepted() {
        GradingQuestion talk = question(QuestionType.SPOKEN_RESPONSE, SectionType.SPEAKING);

        assertThatCode(() -> SubmissionGrader.validate(List.of(new SubmittedAnswer(talk.id(), List.of())), only(talk)))
                .doesNotThrowAnyException();
    }

    @Test
    void aTextEntryAnswerIsStillLimitedToTwoHundredCharacters() {
        GradingQuestion gap = question(QuestionType.TEXT_ENTRY, SectionType.READING);

        assertThatCode(() -> SubmissionGrader
                .validate(List.of(new SubmittedAnswer(gap.id(), List.of(), "a".repeat(200))), only(gap)))
                        .doesNotThrowAnyException();
        assertThatThrownBy(() -> SubmissionGrader
                .validate(List.of(new SubmittedAnswer(gap.id(), List.of(), "a".repeat(201))), only(gap)))
                        .isInstanceOf(BadRequestException.class)
                        .satisfies(thrown -> assertThat(codeOf(thrown)).isEqualTo("TEXT_ANSWER_TOO_LONG"));
    }

    @Test
    void aWrittenOrSpokenAnswerIsNeverGradedByAnAnswerKey() {
        for (GradingQuestion response : List.of(question(QuestionType.WRITTEN_RESPONSE, SectionType.WRITING),
                question(QuestionType.SPOKEN_RESPONSE, SectionType.SPEAKING))) {
            assertThatThrownBy(() -> SubmissionGrader.grade(UUID.randomUUID(),
                    List.of(new SubmittedAnswer(response.id(), List.of())), only(response), Instant.now()))
                            .isInstanceOf(BadRequestException.class)
                            .satisfies(thrown -> assertThat(codeOf(thrown)).isEqualTo("RESPONSE_NOT_ACCEPTED_HERE"));
        }
    }
}
