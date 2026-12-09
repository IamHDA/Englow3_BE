package com.englow3.exam.entity;

import java.math.BigDecimal;
import java.util.UUID;

import com.englow3.shared.persistence.BasePersistedEntity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;
import lombok.Getter;

@Entity
@Table(name = "exam_sections")
@Getter
public class ExamSection extends BasePersistedEntity {

    @Column(name = "exam_id", nullable = false)
    private UUID examId;

    @Enumerated(EnumType.STRING)
    @Column(name = "section_type", nullable = false)
    private SectionType sectionType;

    @Column(name = "order_no", nullable = false)
    private int orderNo;

    @Column(name = "max_raw_score", nullable = false)
    private BigDecimal maxRawScore;

    @Column(name = "is_scored_by_criteria", nullable = false)
    private boolean scoredByCriteria;

    @Column(name = "time_limit_seconds")
    private Integer timeLimitSeconds;

    protected ExamSection() {
    }

    public static ExamSection create(UUID examId, SectionType sectionType, int orderNo, BigDecimal maxRawScore,
            boolean scoredByCriteria, Integer timeLimitSeconds) {
        ExamSection section = new ExamSection();
        section.id = UUID.randomUUID();
        section.examId = examId;
        section.sectionType = sectionType;
        section.orderNo = orderNo;
        section.maxRawScore = maxRawScore;
        section.scoredByCriteria = scoredByCriteria;
        section.timeLimitSeconds = timeLimitSeconds;
        return section;
    }
}
