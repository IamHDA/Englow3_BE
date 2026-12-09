package com.englow3.exam.dto.result;

import java.time.Instant;
import java.util.UUID;

import com.englow3.exam.entity.CertificateType;
import com.englow3.exam.entity.CertificateVariant;
import com.englow3.exam.entity.Exam;
import com.englow3.exam.entity.ExamStatus;
import com.englow3.exam.entity.ExamType;
import com.englow3.exam.entity.TargetLevel;

public record ExamListItemResult(UUID id, String title, ExamType examType, CertificateType certificateType,
        CertificateVariant certificateVariant, TargetLevel targetLevel, ExamStatus status, UUID createdByUserId,
        Instant publishedAt, Instant createdAt, Instant submittedForReviewAt, String reviewNote) {

    public static ExamListItemResult of(Exam exam) {
        return new ExamListItemResult(exam.getId(), exam.getTitle(), exam.getExamType(), exam.getCertificateType(),
                exam.getCertificateVariant(), exam.getTargetLevel(), exam.getStatus(), exam.getCreatedByUserId(),
                exam.getPublishedAt(), exam.getCreatedAt(), exam.getReview().getSubmittedForReviewAt(),
                exam.getReview().getReviewNote());
    }
}
