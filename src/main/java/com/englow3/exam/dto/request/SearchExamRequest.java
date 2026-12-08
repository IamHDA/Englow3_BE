package com.englow3.exam.dto.request;

import com.englow3.exam.entity.ExamStatus;
import com.englow3.exam.entity.ExamType;

import jakarta.validation.constraints.Size;

public record SearchExamRequest(ExamStatus status, ExamType examType, @Size(max = 100) String title) {
}
