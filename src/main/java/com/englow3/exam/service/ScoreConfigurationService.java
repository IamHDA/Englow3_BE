package com.englow3.exam.service;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDate;
import java.util.List;
import java.util.Comparator;
import java.util.Objects;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import com.englow3.exam.dto.command.ConfigureIeltsScoresCommand;
import com.englow3.exam.dto.command.ConfigureToeicScoresCommand;
import com.englow3.exam.dto.command.ImportIeltsScoresCommand;
import com.englow3.exam.dto.command.ImportToeicScoresCommand;
import com.englow3.exam.dto.result.ScoreConversionResult;
import com.englow3.exam.entity.CertificateType;
import com.englow3.exam.repository.ScoreConversionRepository;
import com.englow3.exam.helper.IeltsScoring;
import com.englow3.exam.helper.ScoreTableFile;
import com.englow3.exam.helper.ToeicScoring;
import com.englow3.exam.helper.ToeicTableFile;
import com.englow3.shared.error.*;
import com.englow3.user.api.UserDirectory;
import tools.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;

@Service
@RequiredArgsConstructor
public class ScoreConfigurationService {
    private final ScoreConversionRepository conversionRepo;
    private final UserDirectory userDirectory;
    private final Clock clock;
    private final ObjectMapper mapper;

    @Transactional(readOnly = true)
    public List<ScoreConversionResult> toeic() {
        return table(CertificateType.TOEIC);
    }

    @Transactional(readOnly = true)
    public List<ScoreConversionResult> ielts() {
        return table(CertificateType.IELTS);
    }

    private List<ScoreConversionResult> table(CertificateType certificate) {
        return conversionRepo.findByCertificateType(certificate).stream()
                .map(r -> new ScoreConversionResult(r.getId(), r.getSectionType(), r.getCertificateVariant(),
                        r.getRawScoreFrom(), r.getRawScoreTo(), r.getConvertedScore(), r.getEffectiveFrom(),
                        r.getSourceReference()))
                .sorted(Comparator.comparing(ScoreConversionResult::effectiveFrom).reversed()
                        .thenComparing(ScoreConversionResult::sectionType)
                        .thenComparing(ScoreConversionResult::certificateVariant,
                                Comparator.nullsFirst(Comparator.naturalOrder()))
                        .thenComparingInt(ScoreConversionResult::rawScoreFrom))
                .toList();
    }

    @Transactional
    public List<ScoreConversionResult> configure(ConfigureToeicScoresCommand command) {
        // ------------- [1]. A complete table with a source and a date not in the past -------------
        ToeicScoring.requireCompleteTable(command.rows());
        requireReference(command.effectiveFrom(), command.sourceReference());
        // ------------- [2]. One table per date, written under a lock -------------
        conversionRepo.lockConfiguration();
        if (conversionRepo.existsByCertificateTypeAndEffectiveFrom(CertificateType.TOEIC, command.effectiveFrom()))
            throw new ConflictException("SCORE_TABLE_EXISTS",
                    "This date already has a table; publish a new version on a later date");
        // ------------- [3]. Store it and return every table -------------
        String json = mapper.writeValueAsString(command.rows());
        conversionRepo.insertToeicTable(json, command.effectiveFrom(), command.sourceReference().strip(),
                userDirectory.requireCurrentUserId());
        return toeic();
    }

    @Transactional
    public List<ScoreConversionResult> importTable(ImportToeicScoresCommand command) {
        // ------------- [1]. Read the file into rows, then publish them as if typed -------------
        return configure(new ConfigureToeicScoresCommand(command.effectiveFrom(), command.sourceReference(),
                ToeicTableFile.read(command.filename(), command.content())));
    }

    @Transactional
    public List<ScoreConversionResult> configureIelts(ConfigureIeltsScoresCommand command) {
        // ------------- [1]. Complete tracks with a source and a date not in the past -------------
        List<IeltsScoring.Track> tracks = IeltsScoring.requireCompleteTable(command.rows());
        requireReference(command.effectiveFrom(), command.sourceReference());
        // ------------- [2]. One table per track and date, written under a lock -------------
        // Tracks are looked up apart (BandConversion), so a date may add a track another table on it lacks.
        conversionRepo.lockConfiguration();
        boolean taken = conversionRepo.findByCertificateType(CertificateType.IELTS).stream()
                .anyMatch(r -> r.getEffectiveFrom().equals(command.effectiveFrom())
                        && tracks.stream().anyMatch(t -> t.sectionType() == r.getSectionType()
                                && Objects.equals(t.certificateVariant(), r.getCertificateVariant())));
        if (taken)
            throw new ConflictException("SCORE_TABLE_EXISTS",
                    "This date already has a table for one of these skills; publish a new version on a later date");
        // ------------- [3]. Store it with the CEFR level of each band and return every table -------------
        String json = mapper.writeValueAsString(command.rows().stream()
                .map(r -> new IeltsRow(r.sectionType().name(),
                        r.certificateVariant() == null ? null : r.certificateVariant().name(), r.rawScoreFrom(),
                        r.rawScoreTo(), r.convertedScore(), IeltsScoring.cefrOf(r.convertedScore())))
                .toList());
        conversionRepo.insertIeltsTable(json, command.effectiveFrom(), command.sourceReference().strip(),
                userDirectory.requireCurrentUserId());
        return ielts();
    }

    @Transactional
    public List<ScoreConversionResult> importIeltsTable(ImportIeltsScoresCommand command) {
        // ------------- [1]. Read the file into rows, then publish them as if typed -------------
        return configureIelts(new ConfigureIeltsScoresCommand(command.effectiveFrom(), command.sourceReference(),
                ScoreTableFile.read(command.filename(), command.content(), "IELTS_FILE_INVALID", true).stream()
                        .map(l -> new ConfigureIeltsScoresCommand.Row(l.sectionType(), l.variant(), l.rawScoreFrom(),
                                l.rawScoreTo(), l.convertedScore()))
                        .toList()));
    }

    private void requireReference(LocalDate effectiveFrom, String sourceReference) {
        if (effectiveFrom == null || effectiveFrom.isBefore(LocalDate.now(clock)) || sourceReference == null
                || sourceReference.isBlank() || sourceReference.strip().length() > 1000)
            throw new BadRequestException("SCORE_REFERENCE_REQUIRED",
                    "Supply a reference and a current or future effective date");
    }

    /** A row as insertIeltsTable reads it from JSON. */
    private record IeltsRow(String sectionType, String certificateVariant, int rawScoreFrom, int rawScoreTo,
            BigDecimal convertedScore, String cefrLevel) {
    }
}
