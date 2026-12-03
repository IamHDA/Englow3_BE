package com.englow3.exam.service.impl;

import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import com.englow3.exam.api.SubmittedExamContextReader;
import com.englow3.exam.repository.AttemptAnswerRepository;
import com.englow3.exam.repository.ExamAttemptRepository;
import com.englow3.exam.repository.QuestionRepository;
import com.englow3.exam.repository.QuestionOptionRepository;
import com.englow3.exam.repository.QuestionSetOptionRepository;
import com.englow3.exam.repository.QuestionSetRepository;
import com.englow3.exam.repository.SectionPartRepository;
import com.englow3.exam.entity.ExamAttemptStatus;
import com.englow3.exam.service.ExamAttemptService;
import com.englow3.grading.api.AnswerGrader;
import com.englow3.shared.error.*;
import com.englow3.user.api.UserDirectory;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;

@Service
@RequiredArgsConstructor
public class SubmittedExamContextReaderImpl implements SubmittedExamContextReader {
    private final ExamAttemptRepository attemptRepo;
    private final QuestionRepository questionRepo;
    private final QuestionOptionRepository optionRepo;
    private final QuestionSetRepository questionSetRepo;
    private final QuestionSetOptionRepository setOptionRepo;
    private final SectionPartRepository sectionPartRepo;
    private final AttemptAnswerRepository answerRepo;
    private final ExamAttemptService exams;
    private final AnswerGrader answerGrader;
    private final UserDirectory users;
    private final ObjectMapper mapper;

    @Override
    @Transactional
    public Question read(UUID attemptId, UUID questionId) {
        UUID user = users.requireCurrentUserId();
        var attempt = attemptRepo.findById(attemptId).filter(a -> a.getUserId().equals(user))
                .orElseThrow(() -> new NotFoundException("ATTEMPT_NOT_FOUND", "Exam attempt not found"));
        // Do not call result() for an active attempt: it may finalize an expired exam.
        if (attempt.getStatus() != ExamAttemptStatus.SCORED)
            throw new ConflictException("TUTOR_CONTEXT_NOT_READY", "This exam has not been scored yet");
        var review = exams.result(attemptId).questions().stream().filter(q -> q.questionId().equals(questionId))
                .findFirst().orElseThrow(() -> new NotFoundException("TUTOR_CONTEXT_QUESTION",
                        "Question not in this completed attempt"));
        var question = questionRepo.findById(questionId)
                .orElseThrow(() -> new NotFoundException("TUTOR_CONTEXT_QUESTION", "Question unavailable"));
        var choices = optionRepo.findAllById(java.util.stream.Stream
                .concat(review.selectedOptionIds().stream(), review.correctOptionIds().stream()).distinct().toList());
        var set = questionSetRepo.findById(question.getQuestionSetId())
                .orElseThrow(() -> new NotFoundException("TUTOR_CONTEXT_QUESTION", "Question stimulus unavailable"));
        var part = sectionPartRepo.findById(set.getSectionPartId())
                .orElseThrow(() -> new NotFoundException("TUTOR_CONTEXT_QUESTION", "Question part unavailable"));
        String selected = choices.stream()
                .filter(o -> o.getQuestionId().equals(questionId) && review.selectedOptionIds().contains(o.getId()))
                .map(o -> o.getContent()).collect(java.util.stream.Collectors.joining("; "));
        String correct = choices.stream()
                .filter(o -> o.getQuestionId().equals(questionId) && review.correctOptionIds().contains(o.getId()))
                .map(o -> o.getContent()).collect(java.util.stream.Collectors.joining("; "));
        if (question.getQuestionType() == com.englow3.exam.entity.QuestionType.MATCHING) {
            // The choice came from the set's shared list, not from options of the question itself.
            var entries = setOptionRepo.findAllById(java.util.stream.Stream
                    .concat(review.selectedOptionIds().stream(), review.correctOptionIds().stream()).distinct()
                    .toList());
            selected = entries.stream().filter(e -> review.selectedOptionIds().contains(e.getId()))
                    .map(e -> e.getLabel() + (e.getContent() == null ? "" : " " + e.getContent()))
                    .collect(java.util.stream.Collectors.joining("; "));
            correct = entries.stream().filter(e -> review.correctOptionIds().contains(e.getId()))
                    .map(e -> e.getLabel() + (e.getContent() == null ? "" : " " + e.getContent()))
                    .collect(java.util.stream.Collectors.joining("; "));
        }
        if (question.getQuestionType() == com.englow3.exam.entity.QuestionType.TEXT_ENTRY) {
            // A typed answer has no options: what the learner wrote and what would have counted are the context.
            selected = review.textAnswer() == null ? "" : review.textAnswer();
            correct = String.join(" / ", review.acceptedAnswers());
        }
        String explanation = review.explanation();
        boolean recordingNotIncluded = false;
        if (question.getQuestionType() == com.englow3.exam.entity.QuestionType.WRITTEN_RESPONSE
                || question.getQuestionType() == com.englow3.exam.entity.QuestionType.SPOKEN_RESPONSE) {
            // A Writing or Speaking answer has no options: the context is what was written (or said) and its marking.
            boolean spoken = question.getQuestionType() == com.englow3.exam.entity.QuestionType.SPOKEN_RESPONSE;
            var grading = answerRepo.findByExamAttemptId(attemptId).stream()
                    .filter(a -> a.getQuestionId().equals(questionId)).findFirst()
                    .flatMap(a -> answerGrader.current(java.util.List.of(a.getId())).stream().findFirst());
            selected = clip(spoken ? grading.map(AnswerGrader.Grading::transcript).orElse(null) : review.textAnswer(),
                    1800);
            correct = "";
            explanation = grading.filter(g -> "COMPLETED".equals(g.status())).map(this::feedback).orElse(explanation);
            recordingNotIncluded = spoken;
        }
        String passage = clip(set.getContent(), 1400) + "\n" + clip(part.getContent(), 400);
        String instruction = clip(part.getInstruction(), 200) + "\n" + clip(set.getInstruction(), 200);
        return new Question(attemptId, questionId, clip(question.getContent(), 1000), passage, instruction,
                clip(selected, 1800), clip(correct, 500), clip(explanation, 1400), review.correct(),
                review.awardedRawScore(), question.getMaxRawScore(),
                recordingNotIncluded || set.getAudioObjectKey() != null || part.getAudioObjectKey() != null,
                set.getImageObjectKey() != null || part.getImageObjectKey() != null);
    }

    /** The marking report as plain text: the overall band, the summary and the feedback of each criterion. */
    private String feedback(AnswerGrader.Grading grading) {
        StringBuilder feedback = new StringBuilder();
        if (grading.overall() != null)
            feedback.append("Estimated overall band: ").append(grading.overall()).append('\n');
        try {
            JsonNode report = grading.report() == null ? null : mapper.readTree(grading.report());
            if (report != null && report.isObject()) {
                for (String key : java.util.List.of("summary", "strengths", "improvements")) {
                    JsonNode value = report.path(key);
                    if (value.isString())
                        feedback.append(key).append(": ").append(value.asString("")).append('\n');
                    else if (value.isArray())
                        for (JsonNode item : value)
                            if (item.isString())
                                feedback.append(item.asString("")).append('\n');
                }
                for (JsonNode criterion : report.path("criteria"))
                    feedback.append(criterion.path("key").asString("")).append(": ")
                            .append(criterion.path("feedback").asString("")).append('\n');
            }
        } catch (JacksonException unreadable) {
            // The overall band alone still says something; an unreadable report is not worth failing the chat for.
        }
        return feedback.toString();
    }

    private static String clip(String text, int max) {
        if (text == null)
            return "";
        return text.codePointCount(0, text.length()) <= max ? text
                : text.substring(0, text.offsetByCodePoints(0, max)) + " [truncated]";
    }
}
