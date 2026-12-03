package com.englow3.exam.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import com.englow3.exam.dto.command.UpdateExamContentCommand;
import com.englow3.exam.dto.command.UpdateExamContentCommand.PartCommand;
import com.englow3.exam.dto.command.UpdateExamContentCommand.QuestionCommand;
import com.englow3.exam.dto.command.UpdateExamContentCommand.QuestionSetCommand;
import com.englow3.exam.dto.command.UpdateExamContentCommand.SectionCommand;
import com.englow3.exam.dto.result.AuthoringResult;
import com.englow3.exam.dto.result.ExamMediaResult;
import com.englow3.exam.entity.DifficultyLevel;
import com.englow3.exam.entity.QuestionType;
import com.englow3.exam.entity.ResponseTaskType;
import com.englow3.exam.entity.SectionType;
import com.englow3.exam.entity.SkillType;
import com.englow3.exam.service.impl.GeneratedPaperWriterImpl;
import com.englow3.shared.error.BadRequestException;
import tools.jackson.databind.json.JsonMapper;

import jakarta.validation.Validation;

/** Where generated media lands in the paper's tree: the chart on Task 1's question set, the audio on its part. */
class GeneratedPaperWriterTest {

    private final AdminExamService exams = mock(AdminExamService.class);
    private final ExamContentService content = mock(ExamContentService.class);
    private final ExamReviewService reviews = mock(ExamReviewService.class);
    private final GeneratedPaperWriterImpl writer = new GeneratedPaperWriterImpl(exams, content, reviews,
            JsonMapper.builderWithJackson2Defaults().build(), Validation.buildDefaultValidatorFactory().getValidator());

    private final UUID author = UUID.randomUUID();
    private final UUID examId = UUID.randomUUID();

    private QuestionCommand written(ResponseTaskType task) {
        return new QuestionCommand(QuestionType.WRITTEN_RESPONSE, "write", DifficultyLevel.MEDIUM, SkillType.WRITING,
                null, 1, BigDecimal.TEN, null, null, List.of(), List.of(), List.of(), "notes", null, 150, task);
    }

    private QuestionSetCommand set(QuestionCommand question) {
        return new QuestionSetCommand(null, null, 1, null, null, null, null, List.of(question));
    }

    private SectionCommand section(SectionType type, List<PartCommand> parts) {
        return new SectionCommand(type, 1, BigDecimal.TEN, type == SectionType.WRITING, 3600, parts);
    }

    private PartCommand part(int order, QuestionSetCommand... sets) {
        return new PartCommand(order, "Part " + order, null, null, null, null, List.of(sets));
    }

    private void paperIs(SectionCommand... sections) {
        when(exams.generatedAuthoringDetail(examId, author)).thenReturn(new AuthoringResult(examId, 1, "DRAFT", null,
                null, new UpdateExamContentCommand(examId, List.of(sections)), java.util.Map.of()));
    }

    private UpdateExamContentCommand saved() {
        ArgumentCaptor<UpdateExamContentCommand> saved = ArgumentCaptor.forClass(UpdateExamContentCommand.class);
        verify(content).replaceGeneratedContent(saved.capture(), eq(author));
        return saved.getValue();
    }

    @Test
    void theChartLandsOnTheQuestionSetHoldingTaskOneAndNowhereElse() {
        paperIs(section(SectionType.LISTENING, List.of(part(1))), section(SectionType.WRITING, List
                .of(part(1, set(written(ResponseTaskType.TASK_1))), part(2, set(written(ResponseTaskType.TASK_2))))));

        writer.attachTask1Chart(author, examId, examId + "/images/chart.png");

        var sections = saved().sections();
        var writing = sections.get(1).parts();
        assertThat(writing.get(0).questionSets().getFirst().imageObjectKey()).isEqualTo(examId + "/images/chart.png");
        assertThat(writing.get(1).questionSets().getFirst().imageObjectKey()).isNull();
        assertThat(writing.get(0).imageObjectKey()).isNull();
        // everything else of the question survives the rewrite
        QuestionCommand task1 = writing.get(0).questionSets().getFirst().questions().getFirst();
        assertThat(task1.taskType()).isEqualTo(ResponseTaskType.TASK_1);
        assertThat(task1.rubricNotes()).isEqualTo("notes");
        assertThat(task1.minimumWords()).isEqualTo(150);
    }

    @Test
    void aPaperWithoutATaskOneQuestionIsRefusedAndLeftAlone() {
        paperIs(section(SectionType.LISTENING, List.of(part(1))),
                section(SectionType.WRITING, List.of(part(1, set(written(ResponseTaskType.TASK_2))))));

        assertThatThrownBy(() -> writer.attachTask1Chart(author, examId, "k")).isInstanceOf(BadRequestException.class)
                .extracting(e -> ((BadRequestException) e).getCode()).isEqualTo("GENERATED_PAPER_NO_TASK_1");

        verify(content, never()).replaceGeneratedContent(any(), any());
    }

    @Test
    void aListeningAndReadingPaperHasNowhereToPutTheChart() {
        paperIs(section(SectionType.LISTENING, List.of(part(1))), section(SectionType.READING, List.of(part(1))));

        assertThatThrownBy(() -> writer.attachTask1Chart(author, examId, "k")).isInstanceOf(BadRequestException.class);

        verify(content, never()).replaceGeneratedContent(any(), any());
    }

    @Test
    void listeningAudioLandsOnItsPartOnly() {
        paperIs(section(SectionType.LISTENING, List.of(part(1), part(2))),
                section(SectionType.WRITING, List.of(part(1, set(written(ResponseTaskType.TASK_1))))));

        writer.attachListeningAudio(author, examId, 2, "audio-key");

        var sections = saved().sections();
        assertThat(sections.get(0).parts().get(0).audioObjectKey()).isNull();
        assertThat(sections.get(0).parts().get(1).audioObjectKey()).isEqualTo("audio-key");
        assertThat(sections.get(1).parts().getFirst().audioObjectKey()).isNull();
    }

    @Test
    void imagesAreStoredAsPngThroughTheExamMediaRoute() {
        byte[] png = { 1, 2, 3 };
        when(content.uploadMedia(examId, png, "image/png")).thenReturn(new ExamMediaResult(examId + "/images/x.png"));

        assertThat(writer.uploadImage(examId, png)).isEqualTo(examId + "/images/x.png");
    }

    @Test
    void submittingGoesThroughTheReviewService() {
        writer.submitForReview(examId);

        verify(reviews).submitForReview(new com.englow3.exam.dto.command.SubmitExamForReviewCommand(examId));
    }
}
