package com.englow3.support;

import org.springframework.test.util.ReflectionTestUtils;

import com.englow3.exam.entity.Exam;

/** Unit tests build a paper with no section rows, so they say how long its sections would add up to. */
public final class TestExams {

    private TestExams() {
    }

    public static Exam lasting(int durationSeconds, Exam exam) {
        ReflectionTestUtils.setField(exam, "durationSeconds", durationSeconds);
        return exam;
    }
}
