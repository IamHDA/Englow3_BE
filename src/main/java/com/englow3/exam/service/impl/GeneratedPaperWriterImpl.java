package com.englow3.exam.service.impl;

import java.util.List;
import java.util.UUID;
import java.util.function.UnaryOperator;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.englow3.exam.api.GeneratedPaperWriter;
import com.englow3.exam.dto.command.SaveAuthoringCommand;
import com.englow3.exam.dto.command.SubmitExamForReviewCommand;
import com.englow3.exam.dto.command.UpdateExamContentCommand;
import com.englow3.exam.dto.command.UpdateExamContentCommand.PartCommand;
import com.englow3.exam.dto.command.UpdateExamContentCommand.QuestionSetCommand;
import com.englow3.exam.dto.command.UpdateExamContentCommand.SectionCommand;
import com.englow3.exam.dto.request.SaveAuthoringRequest;
import com.englow3.exam.entity.ResponseTaskType;
import com.englow3.exam.entity.SectionType;
import com.englow3.exam.service.AdminExamService;
import com.englow3.exam.service.ExamContentService;
import com.englow3.exam.service.ExamReviewService;
import com.englow3.shared.error.BadRequestException;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validator;
import lombok.RequiredArgsConstructor;

@Service
@RequiredArgsConstructor
public class GeneratedPaperWriterImpl implements GeneratedPaperWriter {

    private final AdminExamService exams;
    private final ExamContentService content;
    private final ExamReviewService reviews;
    private final ObjectMapper mapper;
    private final Validator validator;

    @Override
    @Transactional
    public UUID createDraft(UUID authorId, String authoringJson) {
        SaveAuthoringRequest request;
        try {
            request = mapper.readValue(authoringJson, SaveAuthoringRequest.class);
        } catch (JacksonException unreadable) {
            throw new BadRequestException("GENERATED_PAPER_UNREADABLE", "The generated paper is not valid JSON");
        }
        var violations = validator.validate(request);
        if (!violations.isEmpty()) {
            ConstraintViolation<SaveAuthoringRequest> first = violations.iterator().next();
            throw new BadRequestException("GENERATED_PAPER_INVALID",
                    "%s %s".formatted(first.getPropertyPath(), first.getMessage()));
        }
        return exams.saveAuthoring(SaveAuthoringCommand.of(null, request), authorId).id();
    }

    @Override
    public String uploadAudio(UUID examId, byte[] mp3) {
        return content.uploadMedia(examId, mp3, "audio/mpeg").objectKey();
    }

    @Override
    @Transactional
    public void attachListeningAudio(UUID authorId, UUID examId, int partOrderNo, String objectKey) {
        replaceSections(authorId, examId,
                sections -> sections.stream()
                        .map(s -> s.sectionType() != SectionType.LISTENING ? s
                                : withParts(s,
                                        p -> p.orderNo() != partOrderNo ? p
                                                : new PartCommand(p.orderNo(), p.title(), p.instruction(), p.content(),
                                                        objectKey, p.imageObjectKey(), p.questionSets())))
                        .toList());
    }

    @Override
    public String uploadImage(UUID examId, byte[] png) {
        return content.uploadMedia(examId, png, "image/png").objectKey();
    }

    @Override
    @Transactional
    public void attachTask1Chart(UUID authorId, UUID examId, String objectKey) {
        replaceSections(authorId, examId, sections -> {
            if (sections.stream().filter(s -> s.sectionType() == SectionType.WRITING).flatMap(s -> s.parts().stream())
                    .flatMap(p -> p.questionSets().stream()).noneMatch(GeneratedPaperWriterImpl::holdsTask1)) {
                throw new BadRequestException("GENERATED_PAPER_NO_TASK_1",
                        "The paper has no Writing Task 1 question set to carry the chart");
            }
            return sections.stream()
                    .map(s -> s.sectionType() != SectionType.WRITING ? s
                            : withParts(s,
                                    p -> new PartCommand(p.orderNo(), p.title(), p.instruction(), p.content(),
                                            p.audioObjectKey(), p.imageObjectKey(),
                                            p.questionSets().stream().map(qs -> !holdsTask1(qs) ? qs
                                                    : new QuestionSetCommand(qs.title(), qs.instruction(), qs.orderNo(),
                                                            qs.content(), qs.audioObjectKey(), objectKey,
                                                            qs.sourceQuestionSetId(), qs.questions(), qs.setOptions()))
                                                    .toList())))
                    .toList();
        });
    }

    @Override
    @Transactional
    public void submitForReview(UUID examId) {
        reviews.submitForReview(new SubmitExamForReviewCommand(examId));
    }

    private void replaceSections(UUID authorId, UUID examId, UnaryOperator<List<SectionCommand>> change) {
        var tree = exams.generatedAuthoringDetail(examId, authorId).content();
        content.replaceGeneratedContent(new UpdateExamContentCommand(examId, change.apply(tree.sections())), authorId);
    }

    private static SectionCommand withParts(SectionCommand s, UnaryOperator<PartCommand> change) {
        return new SectionCommand(s.sectionType(), s.orderNo(), s.maxRawScore(), s.scoredByCriteria(),
                s.timeLimitSeconds(), s.parts().stream().map(change).toList());
    }

    private static boolean holdsTask1(QuestionSetCommand questionSet) {
        return questionSet.questions().stream().anyMatch(q -> q.taskType() == ResponseTaskType.TASK_1);
    }
}
