package com.englow3.exam.dto.command;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import com.englow3.exam.entity.CertificateVariant;
import com.englow3.exam.entity.SectionType;

/**
 * IELTS bands to publish on a date: any of Listening (no variant), Academic Reading and General Training Reading, each
 * a complete table of correct answers 0..40.
 */
public record ConfigureIeltsScoresCommand(LocalDate effectiveFrom, String sourceReference, List<Row> rows) {
    public record Row(SectionType sectionType, CertificateVariant certificateVariant, int rawScoreFrom, int rawScoreTo,
            BigDecimal convertedScore) {
    }
}
