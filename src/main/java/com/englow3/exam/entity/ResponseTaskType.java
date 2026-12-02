package com.englow3.exam.entity;

/**
 * Which IELTS task a written or spoken response question is, so the grader marks a chart description differently from
 * an argument. The values are the ones {@code assessment_tasks.task_type} uses.
 */
public enum ResponseTaskType {
    TASK_1(QuestionType.WRITTEN_RESPONSE), TASK_2(QuestionType.WRITTEN_RESPONSE), PART_1(QuestionType.SPOKEN_RESPONSE),
    PART_2(QuestionType.SPOKEN_RESPONSE), PART_3(QuestionType.SPOKEN_RESPONSE);

    private final QuestionType questionType;

    ResponseTaskType(QuestionType questionType) {
        this.questionType = questionType;
    }

    public boolean fits(QuestionType type) {
        return questionType == type;
    }

    /** How long a recording of this task may last: Speaking Part 2 is two minutes, any other answer three. */
    public int maximumRecordingSeconds() {
        return this == PART_2 ? 120 : 180;
    }
}
