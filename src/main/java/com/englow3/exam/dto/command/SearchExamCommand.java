package com.englow3.exam.dto.command;

import com.englow3.exam.entity.ExamStatus;
import com.englow3.exam.entity.ExamType;

public record SearchExamCommand(ExamStatus status, ExamType examType, String title) {
}
