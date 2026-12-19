package com.englow3.exam.helper;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import com.englow3.exam.dto.command.ConfigureIeltsScoresCommand.Row;
import com.englow3.exam.entity.CertificateVariant;
import com.englow3.exam.entity.SectionType;
import com.englow3.shared.error.BadRequestException;

/**
 * The rules of a published IELTS table. A table holds one or more tracks: Listening (no variant, the same for Academic
 * and General Training), Academic Reading and General Training Reading. Each track it holds maps every correct count
 * 0..40 to one band 0..9 in half bands, never lower than the band before it.
 */
public final class IeltsScoring {
    public static final int QUESTIONS = 40;

    /** A section with its variant: what {@link BandConversion} looks a score up in. */
    public record Track(SectionType sectionType, CertificateVariant certificateVariant) {
    }

    public static final List<Track> TRACKS = List.of(new Track(SectionType.LISTENING, null),
            new Track(SectionType.READING, CertificateVariant.ACADEMIC),
            new Track(SectionType.READING, CertificateVariant.GENERAL));

    private IeltsScoring() {
    }

    /** The tracks the table holds, in the order of {@link #TRACKS}. Refused unless each is complete. */
    public static List<Track> requireCompleteTable(List<Row> rows) {
        // ------------- [1]. Every row well formed and on a known track -------------
        if (rows == null || rows.isEmpty() || rows.size() > TRACKS.size() * (QUESTIONS + 1))
            throw invalid();
        Set<Track> present = new LinkedHashSet<>();
        for (Row r : rows) {
            if (r == null || r.rawScoreFrom() < 0 || r.rawScoreTo() > QUESTIONS || r.rawScoreFrom() > r.rawScoreTo()
                    || !validBand(r.convertedScore()))
                throw invalid();
            Track track = new Track(r.sectionType(), r.certificateVariant());
            if (!TRACKS.contains(track))
                throw invalid();
            present.add(track);
        }
        // ------------- [2]. Each correct count of each track has one row, never below the band before it -------------
        List<Track> tracks = new ArrayList<>(TRACKS);
        tracks.retainAll(present);
        for (Track track : tracks) {
            BigDecimal previous = BigDecimal.ZERO;
            for (int raw = 0; raw <= QUESTIONS; raw++) {
                final int value = raw;
                List<Row> matches = rows.stream()
                        .filter(r -> r.sectionType() == track.sectionType()
                                && Objects.equals(r.certificateVariant(), track.certificateVariant())
                                && r.rawScoreFrom() <= value && value <= r.rawScoreTo())
                        .toList();
                if (matches.size() != 1 || matches.getFirst().convertedScore().compareTo(previous) < 0)
                    throw invalid();
                previous = matches.getFirst().convertedScore();
            }
        }
        return tracks;
    }

    /**
     * The CEFR level Cambridge aligns an IELTS band with (4.0-5.0 B1, 5.5-6.5 B2, 7.0-8.0 C1, 8.5-9.0 C2), extended
     * downwards as the seeded table is: 3.0-3.5 A2, below that A1.
     */
    public static String cefrOf(BigDecimal band) {
        double b = band.doubleValue();
        if (b >= 8.5)
            return "C2";
        if (b >= 7.0)
            return "C1";
        if (b >= 5.5)
            return "B2";
        if (b >= 4.0)
            return "B1";
        if (b >= 3.0)
            return "A2";
        return "A1";
    }

    private static boolean validBand(BigDecimal band) {
        return band != null && band.signum() >= 0 && band.compareTo(BigDecimal.valueOf(9)) <= 0
                && band.remainder(new BigDecimal("0.5")).signum() == 0;
    }

    private static BadRequestException invalid() {
        return new BadRequestException("IELTS_CONVERSION_INVALID",
                "Provide Listening (no variant) and/or Reading ACADEMIC or GENERAL ranges, each covering every correct count 0..40 once, with nondecreasing bands 0..9 in steps of 0.5");
    }
}
