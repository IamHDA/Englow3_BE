package com.englow3.user.entity;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Arrays;

import org.junit.jupiter.api.Test;

class LearningPurposeTest {

    /** Web and mobile send these numbers; renumbering would silently change what a learner picked. */
    @Test
    void keepsTheNumbersTheApiHasAlwaysUsed() {
        assertThat(Arrays.stream(LearningPurpose.values()).map(LearningPurpose::getId)).containsExactly(1, 2, 3, 4, 5,
                6);
        assertThat(LearningPurpose.fromId(1)).contains(LearningPurpose.CERTIFICATE);
        assertThat(LearningPurpose.fromId(6)).contains(LearningPurpose.TRAVEL);
    }

    @Test
    void findsNothingForANumberItDoesNotKnow() {
        assertThat(LearningPurpose.fromId(7)).isEmpty();
        assertThat(LearningPurpose.fromId(0)).isEmpty();
    }
}
