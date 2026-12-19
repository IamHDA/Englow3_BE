package com.englow3.exam.entity;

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

    public int maximumRecordingSeconds() {
        return this == PART_2 ? 120 : 180;
    }
}
