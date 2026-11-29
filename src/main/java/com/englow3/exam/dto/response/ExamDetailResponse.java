package com.englow3.exam.dto.response;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import com.englow3.exam.dto.result.ExamDetailResult;
import com.englow3.exam.entity.CertificateType;
import com.englow3.exam.entity.CertificateVariant;
import com.englow3.exam.entity.DifficultyLevel;
import com.englow3.exam.entity.ExamStatus;
import com.englow3.exam.entity.ExamType;
import com.englow3.exam.entity.QuestionType;
import com.englow3.exam.entity.ResponseTaskType;
import com.englow3.exam.entity.SectionType;
import com.englow3.exam.entity.SkillType;
import com.englow3.exam.entity.TargetLevel;
import io.swagger.v3.oas.annotations.media.Schema;

/**
 * Four of the five levels below are nested for the same reason as on {@link ExamDetailResult}: each is only ever the
 * field type of the level above it. What this layer adds over the result is real work, not a copy - the part and
 * question set levels swap a stored object key for a presigned URL, the way {@code UserInformationResponse} does for an
 * avatar. {@link QuestionOptionResponse} is the exception, in its own file for the same reason as on the result side.
 */
public record ExamDetailResponse(UUID id, String title, String description, ExamType examType,
        @Schema(nullable = true) CertificateType certificateType,
        @Schema(nullable = true) CertificateVariant certificateVariant,
        @Schema(nullable = true) TargetLevel targetLevel, int durationSeconds, BigDecimal maxRawScore,
        @Schema(nullable = true) BigDecimal passScore, ExamStatus status, int versionNumber, UUID createdByUserId,
        @Schema(nullable = true) Instant publishedAt, Instant createdAt, List<ExamSectionResponse> sections) {

    public static ExamDetailResponse from(ExamDetailResult result) {
        return new ExamDetailResponse(result.id(), result.title(), result.description(), result.examType(),
                result.certificateType(), result.certificateVariant(), result.targetLevel(), result.durationSeconds(),
                result.maxRawScore(), result.passScore(), result.status(), result.versionNumber(),
                result.createdByUserId(), result.publishedAt(), result.createdAt(),
                result.sections().stream().map(ExamSectionResponse::from).toList());
    }

    public record ExamSectionResponse(UUID id, SectionType sectionType, int orderNo, BigDecimal maxRawScore,
            boolean scoredByCriteria, @Schema(nullable = true) Integer timeLimitSeconds,
            List<SectionPartResponse> parts) {

        static ExamSectionResponse from(ExamDetailResult.AdminSection result) {
            return new ExamSectionResponse(result.id(), result.sectionType(), result.orderNo(), result.maxRawScore(),
                    result.scoredByCriteria(), result.timeLimitSeconds(),
                    result.parts().stream().map(SectionPartResponse::from).toList());
        }
    }

    public record SectionPartResponse(UUID id, int orderNo, String title, @Schema(nullable = true) String instruction,
            @Schema(nullable = true) String content, @Schema(nullable = true) String audioUrl,
            @Schema(nullable = true) String imageUrl, List<QuestionSetResponse> questionSets) {

        static SectionPartResponse from(ExamDetailResult.AdminPart result) {
            return new SectionPartResponse(result.id(), result.orderNo(), result.title(), result.instruction(),
                    result.content(), result.audioUrl(), result.imageUrl(),
                    result.questionSets().stream().map(QuestionSetResponse::from).toList());
        }
    }

    public record QuestionSetResponse(UUID id, @Schema(nullable = true) String title,
            @Schema(nullable = true) String instruction, int orderNo, @Schema(nullable = true) String content,
            @Schema(nullable = true) String audioUrl, @Schema(nullable = true) String imageUrl,
            @Schema(nullable = true) UUID sourceQuestionSetId, List<QuestionResponse> questions,
            List<SetOptionResponse> setOptions) {

        static QuestionSetResponse from(ExamDetailResult.QuestionSetResult result) {
            return new QuestionSetResponse(result.id(), result.title(), result.instruction(), result.orderNo(),
                    result.content(), result.audioUrl(), result.imageUrl(), result.sourceQuestionSetId(),
                    result.questions().stream().map(QuestionResponse::from).toList(),
                    result.setOptions().stream().map(SetOptionResponse::from).toList());
        }
    }

    public record SetOptionResponse(UUID id, String label, @Schema(nullable = true) String content, int orderNo) {
        static SetOptionResponse from(ExamDetailResult.SetOptionResult result) {
            return new SetOptionResponse(result.id(), result.label(), result.content(), result.orderNo());
        }
    }

    public record QuestionResponse(UUID id, QuestionType questionType, String content, DifficultyLevel difficultyLevel,
            SkillType skillType, @Schema(nullable = true) String questionCategory, int orderNo, BigDecimal maxRawScore,
            @Schema(nullable = true) String explanation, @Schema(nullable = true) UUID sourceQuestionId,
            List<QuestionOptionResponse> options, List<AcceptedAnswerResponse> acceptedAnswers,
            @Schema(description = "On a MATCHING question, the label of the set's list entry that answers it") List<String> matchingLabels,
            @Schema(nullable = true) String rubricNotes, @Schema(nullable = true) String sampleAnswer,
            @Schema(nullable = true) Integer minimumWords, @Schema(nullable = true) ResponseTaskType taskType) {

        static QuestionResponse from(ExamDetailResult.QuestionResult result) {
            return new QuestionResponse(result.id(), result.questionType(), result.content(), result.difficultyLevel(),
                    result.skillType(), result.questionCategory(), result.orderNo(), result.maxRawScore(),
                    result.explanation(), result.sourceQuestionId(),
                    result.options().stream().map(QuestionOptionResponse::from).toList(),
                    result.acceptedAnswers().stream().map(AcceptedAnswerResponse::from).toList(),
                    result.matchingLabels(), result.rubricNotes(), result.sampleAnswer(), result.minimumWords(),
                    result.taskType());
        }
    }

    public record AcceptedAnswerResponse(UUID id, String text, boolean caseSensitive, int orderNo) {
        static AcceptedAnswerResponse from(ExamDetailResult.AcceptedAnswerResult result) {
            return new AcceptedAnswerResponse(result.id(), result.text(), result.caseSensitive(), result.orderNo());
        }
    }
}
