package com.englow3.exam.dto.request;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

import com.englow3.exam.entity.DifficultyLevel;
import com.englow3.exam.entity.QuestionType;
import com.englow3.exam.entity.ResponseTaskType;
import com.englow3.exam.entity.SectionType;
import com.englow3.exam.entity.SkillType;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;

public record UpdateExamContentRequest(@NotNull List<@NotNull @Valid SectionRequest> sections) {

    public record SectionRequest(@NotNull SectionType sectionType, @PositiveOrZero int orderNo,
            @NotNull BigDecimal maxRawScore, boolean scoredByCriteria, @NotNull @Positive Integer timeLimitSeconds,
            @NotNull List<@NotNull @Valid PartRequest> parts) {
    }

    public record PartRequest(@PositiveOrZero int orderNo, @NotBlank String title, String instruction, String content,
            String audioObjectKey, String imageObjectKey,
            @NotNull List<@NotNull @Valid QuestionSetRequest> questionSets) {
    }

    public record QuestionSetRequest(String title, String instruction, @PositiveOrZero int orderNo, String content,
            String audioObjectKey, String imageObjectKey, UUID sourceQuestionSetId,
            @NotNull List<@NotNull @Valid QuestionRequest> questions,
            @Schema(description = "The list every MATCHING question of this set chooses from; omit when it has none") List<@NotNull @Valid SetOptionRequest> setOptions) {

        public QuestionSetRequest {
            setOptions = setOptions == null ? List.of() : setOptions;
        }
    }

    public record SetOptionRequest(@NotBlank @Size(max = 10) String label, String content,
            @PositiveOrZero int orderNo) {
    }

    public record QuestionRequest(@NotNull QuestionType questionType, @NotBlank String content,
            @NotNull DifficultyLevel difficultyLevel, @NotNull SkillType skillType, String questionCategory,
            @PositiveOrZero int orderNo, @NotNull BigDecimal maxRawScore, String explanation, UUID sourceQuestionId,
            @NotNull List<@NotNull @Valid OptionRequest> options,
            @Schema(description = "Spellings a TEXT_ENTRY question accepts; omit or leave empty on a choice question") List<@NotNull @Valid AcceptedAnswerRequest> acceptedAnswers,
            @Schema(description = "On a MATCHING question, the label of the set's list entry that answers it") List<@NotBlank @Size(max = 10) String> matchingLabels,
            @Schema(description = "WRITTEN_RESPONSE and SPOKEN_RESPONSE only: what the grader is told about the prompt") String rubricNotes,
            @Schema(description = "WRITTEN_RESPONSE and SPOKEN_RESPONSE only") String sampleAnswer,
            @Schema(description = "WRITTEN_RESPONSE only, 1 to 1000; omit for no minimum") Integer minimumWords,
            @Schema(description = "Required on WRITTEN_RESPONSE (TASK_1 or TASK_2) and SPOKEN_RESPONSE (PART_1, PART_2 or PART_3); omit on any other question") ResponseTaskType taskType) {

        public QuestionRequest {
            acceptedAnswers = acceptedAnswers == null ? List.of() : acceptedAnswers;
            matchingLabels = matchingLabels == null ? List.of() : matchingLabels;
        }
    }

    public record AcceptedAnswerRequest(@NotBlank @Size(max = 200) String text, boolean caseSensitive,
            @PositiveOrZero int orderNo) {
    }

    public record OptionRequest(@NotBlank String content, @PositiveOrZero int orderNo, boolean correct,
            String explanation) {
    }
}
