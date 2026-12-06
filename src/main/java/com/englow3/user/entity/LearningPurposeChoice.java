package com.englow3.user.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Embeddable;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;

/**
 * One purpose a learner chose, as a row of {@code user_learning_purposes}: whether it is the one that comes first, and
 * for {@link LearningPurpose#WORK} which field the learner works in. Built by {@link User#selectLearningPurposes} only,
 * which keeps the choices of one learner coherent.
 * <p>
 * Equal by every column: Hibernate tells the rows of the set apart by their values.
 */
@Embeddable
public class LearningPurposeChoice {

    @Enumerated(EnumType.STRING)
    @Column(name = "purpose", nullable = false)
    private LearningPurpose purpose;

    @Column(name = "is_primary", nullable = false)
    private boolean primary;

    @Enumerated(EnumType.STRING)
    @Column(name = "work_field")
    private WorkField workField;

    @Column(name = "work_field_other")
    private String workFieldOther;

    protected LearningPurposeChoice() {
    }

    LearningPurposeChoice(LearningPurpose purpose, boolean primary, WorkField workField, String workFieldOther) {
        this.purpose = purpose;
        this.primary = primary;
        this.workField = workField;
        this.workFieldOther = workFieldOther;
    }

    public LearningPurpose purpose() {
        return purpose;
    }

    public boolean primary() {
        return primary;
    }

    public WorkField workField() {
        return workField;
    }

    public String workFieldOther() {
        return workFieldOther;
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof LearningPurposeChoice that && purpose == that.purpose && primary == that.primary
                && workField == that.workField && java.util.Objects.equals(workFieldOther, that.workFieldOther);
    }

    @Override
    public int hashCode() {
        return java.util.Objects.hash(purpose, primary, workField, workFieldOther);
    }
}
