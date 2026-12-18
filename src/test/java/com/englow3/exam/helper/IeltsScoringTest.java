package com.englow3.exam.helper;

import static org.assertj.core.api.Assertions.*;
import java.math.BigDecimal;
import java.util.*;
import org.junit.jupiter.api.Test;
import com.englow3.exam.dto.command.ConfigureIeltsScoresCommand.Row;
import com.englow3.exam.entity.*;
import com.englow3.shared.error.BadRequestException;

class IeltsScoringTest {
    private static Row row(SectionType section, CertificateVariant variant, int from, int to, String band) {
        return new Row(section, variant, from, to, new BigDecimal(band));
    }

    private List<Row> listeningAndAcademic() {
        return new ArrayList<>(
                List.of(row(SectionType.LISTENING, null, 0, 29, "5.0"), row(SectionType.LISTENING, null, 30, 40, "9.0"),
                        row(SectionType.READING, CertificateVariant.ACADEMIC, 0, 39, "6.5"),
                        row(SectionType.READING, CertificateVariant.ACADEMIC, 40, 40, "9")));
    }

    @Test
    void acceptsCompleteTracksAndNamesThem() {
        assertThat(IeltsScoring.requireCompleteTable(listeningAndAcademic())).containsExactly(
                new IeltsScoring.Track(SectionType.LISTENING, null),
                new IeltsScoring.Track(SectionType.READING, CertificateVariant.ACADEMIC));
        assertThat(IeltsScoring
                .requireCompleteTable(List.of(row(SectionType.READING, CertificateVariant.GENERAL, 0, 40, "0.5"))))
                        .containsExactly(new IeltsScoring.Track(SectionType.READING, CertificateVariant.GENERAL));
    }

    @Test
    void refusesGapsOverlapsWrongVariantsAndBands() {
        for (Row bad : List.of(row(SectionType.LISTENING, null, 40, 40, "9"),
                row(SectionType.READING, null, 0, 40, "5"),
                row(SectionType.LISTENING, CertificateVariant.ACADEMIC, 0, 40, "5"),
                row(SectionType.READING, CertificateVariant.LR, 0, 40, "5"), row(SectionType.WRITING, null, 0, 40, "5"),
                row(SectionType.READING, CertificateVariant.GENERAL, 0, 40, "6.25"),
                row(SectionType.READING, CertificateVariant.GENERAL, 0, 40, "9.5"))) {
            var rows = listeningAndAcademic();
            rows.add(bad);
            assertThatThrownBy(() -> IeltsScoring.requireCompleteTable(rows)).isInstanceOf(BadRequestException.class)
                    .hasFieldOrPropertyWithValue("code", "IELTS_CONVERSION_INVALID");
        }
        var gap = listeningAndAcademic();
        gap.removeFirst();
        assertThatThrownBy(() -> IeltsScoring.requireCompleteTable(gap)).isInstanceOf(BadRequestException.class);
        var decreasing = listeningAndAcademic();
        decreasing.set(1, row(SectionType.LISTENING, null, 30, 40, "4.5"));
        assertThatThrownBy(() -> IeltsScoring.requireCompleteTable(decreasing)).isInstanceOf(BadRequestException.class);
        assertThatThrownBy(() -> IeltsScoring.requireCompleteTable(List.of())).isInstanceOf(BadRequestException.class);
    }

    @Test
    void alignsBandsWithCefrAsTheSeededTableDoes() {
        Map<String, String> expected = Map.of("0", "A1", "2.5", "A1", "3.0", "A2", "3.5", "A2", "4.0", "B1", "5.0",
                "B1", "5.5", "B2", "6.5", "B2", "7.0", "C1", "8.5", "C2");
        expected.forEach((band, cefr) -> assertThat(IeltsScoring.cefrOf(new BigDecimal(band))).isEqualTo(cefr));
    }
}
