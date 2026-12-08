package com.englow3.exam.service;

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
import com.englow3.grading.api.AnswerGrader;
import com.englow3.shared.error.*;
import com.englow3.user.api.UserDirectory;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import com.englow3.exam.entity.QuestionType;
import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.Stream;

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
        // ------------- [1]. The caller's own attempt, already scored, containing this question -------------
        UUID user = users.requireCurrentUserId();
        var attempt = attemptRepo.findById(attemptId).filter(a -> a.getUserId().equals(user))
                .orElseThrow(() -> new NotFoundException("ATTEMPT_NOT_FOUND", "Exam attempt not found"));
        if (attempt.getStatus() != ExamAttemptStatus.SCORED)
            throw new ConflictException("TUTOR_CONTEXT_NOT_READY", "This exam has not been scored yet");
        var review = exams.result(attemptId).questions().stream().filter(q -> q.questionId().equals(questionId))
                .findFirst().orElseThrow(() -> new NotFoundException("TUTOR_CONTEXT_QUESTION",
                        "Question not in this completed attempt"));
        // ------------- [2]. The question with its set and part, which carry the passage -------------
        var question = questionRepo.findById(questionId)
                .orElseThrow(() -> new NotFoundException("TUTOR_CONTEXT_QUESTION", "Question unavailable"));
        var choices = optionRepo.findAllById(Stream
                .concat(review.selectedOptionIds().stream(), review.correctOptionIds().stream()).distinct().toList());
        var set = questionSetRepo.findById(question.getQuestionSetId())
                .orElseThrow(() -> new NotFoundException("TUTOR_CONTEXT_QUESTION", "Question stimulus unavailable"));
        var part = sectionPartRepo.findById(set.getSectionPartId())
                .orElseThrow(() -> new NotFoundException("TUTOR_CONTEXT_QUESTION", "Question part unavailable"));
        // ------------- [3]. What the learner chose and what was right, as text -------------
        String selected = choices.stream()
                .filter(o -> o.getQuestionId().equals(questionId) && review.selectedOptionIds().contains(o.getId()))
                .map(o -> o.getContent()).collect(Collectors.joining("; "));
        String correct = choices.stream()
                .filter(o -> o.getQuestionId().equals(questionId) && review.correctOptionIds().contains(o.getId()))
                .map(o -> o.getContent()).collect(Collectors.joining("; "));
        if (question.getQuestionType() == QuestionType.MATCHING) {
            var entries = setOptionRepo
                    .findAllById(Stream.concat(review.selectedOptionIds().stream(), review.correctOptionIds().stream())
                            .distinct().toList());
            selected = entries.stream().filter(e -> review.selectedOptionIds().contains(e.getId()))
                    .map(e -> e.getLabel() + (e.getContent() == null ? "" : " " + e.getContent()))
                    .collect(Collectors.joining("; "));
            correct = entries.stream().filter(e -> review.correctOptionIds().contains(e.getId()))
                    .map(e -> e.getLabel() + (e.getContent() == null ? "" : " " + e.getContent()))
                    .collect(Collectors.joining("; "));
        }
        if (question.getQuestionType() == QuestionType.TEXT_ENTRY) {
            selected = review.textAnswer() == null ? "" : review.textAnswer();
            correct = String.join(" / ", review.acceptedAnswers());
        }
        // ------------- [4]. Written or spoken: the learner's text or transcript and the marker's feedback instead
        // -------------
        String explanation = review.explanation();
        boolean recordingNotIncluded = false;
        if (question.getQuestionType() == QuestionType.WRITTEN_RESPONSE
                || question.getQuestionType() == QuestionType.SPOKEN_RESPONSE) {
            boolean spoken = question.getQuestionType() == QuestionType.SPOKEN_RESPONSE;
            var grading = answerRepo.findByExamAttemptId(attemptId).stream()
                    .filter(a -> a.getQuestionId().equals(questionId)).findFirst()
                    .flatMap(a -> answerGrader.current(List.of(a.getId())).stream().findFirst());
            selected = clip(spoken ? grading.map(AnswerGrader.Grading::transcript).orElse(null) : review.textAnswer(),
                    1800);
            correct = "";
            explanation = grading.filter(g -> "COMPLETED".equals(g.status())).map(this::feedback).orElse(explanation);
            recordingNotIncluded = spoken;
        }
        // ------------- [5]. Clip every part so the tutor prompt stays bounded -------------
        String passage = clip(set.getContent(), 1400) + "\n" + clip(part.getContent(), 400);
        String instruction = clip(part.getInstruction(), 200) + "\n" + clip(set.getInstruction(), 200);
        return new Question(attemptId, questionId, clip(question.getContent(), 1000), passage, instruction,
                clip(selected, 1800), clip(correct, 500), clip(explanation, 1400), review.correct(),
                review.awardedRawScore(), question.getMaxRawScore(),
                recordingNotIncluded || set.getAudioObjectKey() != null || part.getAudioObjectKey() != null,
                set.getImageObjectKey() != null || part.getImageObjectKey() != null);
    }

    private String feedback(AnswerGrader.Grading grading) {
        // ------------- [1]. The overall band -------------
        StringBuilder feedback = new StringBuilder();
        if (grading.overall() != null)
            feedback.append("Estimated overall band: ").append(grading.overall()).append('\n');
        // ------------- [2]. Summary, strengths, improvements, then each criterion; an unreadable report adds nothing
        // -------------
        try {
            JsonNode report = grading.report() == null ? null : mapper.readTree(grading.report());
            if (report != null && report.isObject()) {
                for (String key : List.of("summary", "strengths", "improvements")) {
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
