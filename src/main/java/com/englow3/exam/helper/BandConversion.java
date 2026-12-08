package com.englow3.exam.helper;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;

import com.englow3.exam.entity.CertificateVariant;
import com.englow3.exam.entity.ScoreConversion;
import com.englow3.exam.entity.SectionType;

public final class BandConversion {

    private BandConversion() {
    }

    public static Optional<BigDecimal> convert(List<ScoreConversion> rows, CertificateVariant variant,
            SectionType sectionType, BigDecimal rawScore, BigDecimal maxRawScore, LocalDate scoredOn) {
        // ------------- [1]. Only whole-point scores convert -------------
        if (rawScore == null || maxRawScore == null) {
            return Optional.empty();
        }
        int raw;
        int max;
        try {
            raw = rawScore.stripTrailingZeros().intValueExact();
            max = maxRawScore.stripTrailingZeros().intValueExact();
        } catch (ArithmeticException notWholePoints) {
            return Optional.empty();
        }
        // ------------- [2]. Keep this section's rows, for this variant, already in force on the score date
        // -------------
        List<ScoreConversion> table = rows.stream().filter(row -> row.getSectionType() == sectionType)
                .filter(row -> row.getCertificateVariant() == null || row.getCertificateVariant() == variant)
                .filter(row -> !row.getEffectiveFrom().isAfter(scoredOn)).toList();
        Optional<LocalDate> inForce = table.stream().map(ScoreConversion::getEffectiveFrom)
                .max(Comparator.naturalOrder());
        if (inForce.isEmpty()) {
            return Optional.empty();
        }
        // ------------- [3]. Of the latest table, prefer rows naming the variant over the generic ones -------------
        List<ScoreConversion> current = table.stream().filter(row -> row.getEffectiveFrom().equals(inForce.get()))
                .toList();
        boolean named = current.stream().anyMatch(row -> row.getCertificateVariant() != null);
        List<ScoreConversion> chosen = current.stream().filter(row -> named == (row.getCertificateVariant() != null))
                .toList();
        // ------------- [4]. The table must be written for this section's maximum, then look the score up -------------
        int tableMax = chosen.stream().mapToInt(ScoreConversion::getRawScoreTo).max().orElse(-1);
        if (tableMax != max) {
            return Optional.empty();
        }
        return chosen.stream().filter(row -> row.covers(raw)).map(ScoreConversion::getConvertedScore).findFirst();
    }
}
