package com.englow3.user.entity;

import java.util.Objects;

import jakarta.persistence.Column;
import jakarta.persistence.Embeddable;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;

/**
 * One purpose a learner chose, as a row of {@code user_learning_purposes}, and whether it is the one that comes first.
 * Built by {@link User#selectLearningPurposes} only, which keeps exactly one choice of a learner first.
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

    protected LearningPurposeChoice() {
    }

    LearningPurposeChoice(LearningPurpose purpose, boolean primary) {
        this.purpose = purpose;
        this.primary = primary;
    }

    public LearningPurpose purpose() {
        return purpose;
    }

    public boolean primary() {
        return primary;
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof LearningPurposeChoice that && purpose == that.purpose && primary == that.primary;
    }

    @Override
    public int hashCode() {
        return Objects.hash(purpose, primary);
    }
}
