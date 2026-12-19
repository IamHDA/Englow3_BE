package com.englow3.exam.entity;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class ResponseTaskTypeTest {

    @Test
    void speakingPartTwoMayBeRecordedForTwoMinutesAndAnyOtherAnswerForThree() {
        assertThat(ResponseTaskType.PART_2.maximumRecordingSeconds()).isEqualTo(120);
        assertThat(ResponseTaskType.PART_1.maximumRecordingSeconds()).isEqualTo(180);
        assertThat(ResponseTaskType.PART_3.maximumRecordingSeconds()).isEqualTo(180);
    }
}
