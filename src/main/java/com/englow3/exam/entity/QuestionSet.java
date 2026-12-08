package com.englow3.exam.entity;

import java.util.UUID;

import com.englow3.shared.persistence.BasePersistedEntity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import lombok.Getter;

@Entity
@Table(name = "question_sets")
@Getter
public class QuestionSet extends BasePersistedEntity {

    @Column(name = "section_part_id", nullable = false)
    private UUID sectionPartId;

    private String title;

    private String instruction;

    @Column(name = "order_no", nullable = false)
    private int orderNo;

    private String content;

    @Column(name = "audio_object_key")
    private String audioObjectKey;

    @Column(name = "image_object_key")
    private String imageObjectKey;

    @Column(name = "source_question_set_id")
    private UUID sourceQuestionSetId;

    protected QuestionSet() {
    }

    public static QuestionSet create(UUID sectionPartId, String title, String instruction, int orderNo, String content,
            String audioObjectKey, String imageObjectKey, UUID sourceQuestionSetId) {
        QuestionSet questionSet = new QuestionSet();
        questionSet.id = UUID.randomUUID();
        questionSet.sectionPartId = sectionPartId;
        questionSet.title = title;
        questionSet.instruction = instruction;
        questionSet.orderNo = orderNo;
        questionSet.content = content;
        questionSet.audioObjectKey = audioObjectKey;
        questionSet.imageObjectKey = imageObjectKey;
        questionSet.sourceQuestionSetId = sourceQuestionSetId;
        return questionSet;
    }
}
