package com.englow3.exam.entity;

import java.util.UUID;

import com.englow3.shared.persistence.BasePersistedEntity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import lombok.Getter;

@Entity
@Table(name = "question_accepted_answers")
@Getter
public class QuestionAcceptedAnswer extends BasePersistedEntity {

    @Column(name = "question_id", nullable = false)
    private UUID questionId;

    @Column(name = "answer_text", nullable = false)
    private String answerText;

    @Column(name = "is_case_sensitive", nullable = false)
    private boolean caseSensitive;

    @Column(name = "order_no", nullable = false)
    private int orderNo;

    protected QuestionAcceptedAnswer() {
    }

    public static QuestionAcceptedAnswer create(UUID questionId, String answerText, boolean caseSensitive,
            int orderNo) {
        QuestionAcceptedAnswer answer = new QuestionAcceptedAnswer();
        answer.id = UUID.randomUUID();
        answer.questionId = questionId;
        answer.answerText = answerText;
        answer.caseSensitive = caseSensitive;
        answer.orderNo = orderNo;
        return answer;
    }
}
