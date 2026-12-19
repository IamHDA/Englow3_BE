package com.englow3.exam.helper;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.englow3.exam.entity.AttemptAnswer;
import com.englow3.exam.entity.ResponseTaskType;
import com.englow3.exam.entity.SectionType;
import com.englow3.exam.query.ExamGradingQuery.GradingQuestion;

public final class IeltsBand {

    private static final BigDecimal TWO = BigDecimal.valueOf(2);
    private static final BigDecimal THREE = BigDecimal.valueOf(3);
    private static final BigDecimal TOP_BAND = BigDecimal.valueOf(9);

    private IeltsBand() {
    }

    public static BigDecimal round(BigDecimal value) {
        return value.multiply(TWO).setScale(0, RoundingMode.HALF_UP).divide(TWO).setScale(1, RoundingMode.UNNECESSARY);
    }

    public static BigDecimal mean(List<BigDecimal> bands) {
        BigDecimal sum = bands.stream().reduce(BigDecimal.ZERO, BigDecimal::add);
        return round(sum.divide(BigDecimal.valueOf(bands.size()), 4, RoundingMode.HALF_UP));
    }

    public static BigDecimal writing(BigDecimal task1, BigDecimal task2) {
        return round(task1.add(task2.multiply(TWO)).divide(THREE, 4, RoundingMode.HALF_UP));
    }

    public static BigDecimal pointsFor(BigDecimal band, BigDecimal maxRawScore) {
        return band.multiply(maxRawScore).divide(TOP_BAND, 2, RoundingMode.HALF_UP);
    }

    public static BigDecimal bandFor(BigDecimal points, BigDecimal maxRawScore) {
        return maxRawScore.signum() == 0 ? BigDecimal.ZERO
                : round(points.multiply(TOP_BAND).divide(maxRawScore, 4, RoundingMode.HALF_UP));
    }

    public static BigDecimal responseBand(SectionType sectionType, List<AttemptAnswer> answers,
            Map<UUID, GradingQuestion> questions) {
        if (sectionType == SectionType.SPEAKING) {
            return IeltsBand.mean(answers.stream().map(answer -> bandOf(answer, questions)).toList());
        }
        List<BigDecimal> task1 = bandsOf(ResponseTaskType.TASK_1, answers, questions);
        List<BigDecimal> task2 = bandsOf(ResponseTaskType.TASK_2, answers, questions);
        return task1.size() == 1 && task2.size() == 1 ? IeltsBand.writing(task1.get(0), task2.get(0)) : null;
    }

    private static List<BigDecimal> bandsOf(ResponseTaskType taskType, List<AttemptAnswer> answers,
            Map<UUID, GradingQuestion> questions) {
        return answers.stream().filter(answer -> questions.get(answer.getQuestionId()).taskType() == taskType)
                .map(answer -> bandOf(answer, questions)).toList();
    }

    private static BigDecimal bandOf(AttemptAnswer answer, Map<UUID, GradingQuestion> questions) {
        return IeltsBand.bandFor(answer.getAwardedRawScore(), questions.get(answer.getQuestionId()).maxRawScore());
    }

    public static String cefr(BigDecimal band) {
        if (band.compareTo(new BigDecimal("8.5")) >= 0) {
            return "C2";
        }
        if (band.compareTo(new BigDecimal("7.0")) >= 0) {
            return "C1";
        }
        if (band.compareTo(new BigDecimal("5.5")) >= 0) {
            return "B2";
        }
        if (band.compareTo(new BigDecimal("4.0")) >= 0) {
            return "B1";
        }
        return band.compareTo(new BigDecimal("3.0")) >= 0 ? "A2" : "A1";
    }
}
