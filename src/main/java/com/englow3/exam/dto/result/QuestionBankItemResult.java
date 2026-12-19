package com.englow3.exam.dto.result;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

import com.englow3.exam.entity.DifficultyLevel;
import com.englow3.exam.entity.Question;
import com.englow3.exam.entity.QuestionAcceptedAnswer;
import com.englow3.exam.entity.QuestionOption;
import com.englow3.exam.entity.QuestionSetOption;
import com.englow3.exam.entity.QuestionType;
import com.englow3.exam.entity.ResponseTaskType;
import com.englow3.exam.entity.SkillType;

public record QuestionBankItemResult(UUID id, UUID questionSetId, QuestionType questionType, String content,
        DifficultyLevel difficultyLevel, SkillType skillType, String questionCategory, BigDecimal maxRawScore,
        String explanation, List<QuestionOptionResult> options, List<AcceptedAnswer> acceptedAnswers,
        List<String> matchingLabels, List<SetOption> setOptions, String rubricNotes, String sampleAnswer,
        Integer minimumWords, ResponseTaskType taskType) {

    public record AcceptedAnswer(String text, boolean caseSensitive, int orderNo) {
    }

    public record SetOption(String label, String content, int orderNo) {
    }

    public static QuestionBankItemResult of(Question question, List<QuestionOption> options,
            List<QuestionAcceptedAnswer> acceptedAnswers, List<String> matchingLabels,
            List<QuestionSetOption> setOptions) {
        boolean matching = question.getQuestionType() == QuestionType.MATCHING;
        return new QuestionBankItemResult(question.getId(), question.getQuestionSetId(), question.getQuestionType(),
                question.getContent(), question.getDifficultyLevel(), question.getSkillType(),
                question.getQuestionCategory(), question.getMaxRawScore(), question.getExplanation(),
                options.stream().map(QuestionOptionResult::of).toList(),
                acceptedAnswers.stream()
                        .map(a -> new AcceptedAnswer(a.getAnswerText(), a.isCaseSensitive(), a.getOrderNo())).toList(),
                matching ? matchingLabels : List.of(),
                matching ? setOptions.stream().map(o -> new SetOption(o.getLabel(), o.getContent(), o.getOrderNo()))
                        .toList() : List.of(),
                question.getRubricNotes(), question.getSampleAnswer(), question.getMinimumWords(),
                question.getTaskType());
    }
}
