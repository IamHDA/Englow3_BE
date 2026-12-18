package com.englow3.exam.repository;

import java.util.List;

import org.springframework.data.jpa.repository.JpaRepository;

import com.englow3.exam.entity.CertificateType;
import com.englow3.exam.entity.ScoreConversion;
import java.time.LocalDate;
import java.util.UUID;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface ScoreConversionRepository extends JpaRepository<ScoreConversion, Integer> {
    @Query(value = "select cast(pg_advisory_xact_lock(8723149203) as text)", nativeQuery = true)
    String lockConfiguration();

    boolean existsByCertificateTypeAndEffectiveFrom(CertificateType certificateType, LocalDate effectiveFrom);

    @Modifying
    @Query(value = """
            insert into score_conversions(certificate_type, section_type, raw_score_from, raw_score_to, converted_score, effective_from, source_reference, created_by_user_id)
            select 'TOEIC', r."sectionType", r."rawScoreFrom", r."rawScoreTo", r."convertedScore", :day, :source, :actor
            from jsonb_to_recordset(cast(:rows as jsonb)) as r("sectionType" text, "rawScoreFrom" integer, "rawScoreTo" integer, "convertedScore" numeric)
            """, nativeQuery = true)
    int insertToeicTable(@Param("rows") String rows, @Param("day") LocalDate day, @Param("source") String source,
            @Param("actor") UUID actor);

    @Modifying
    @Query(value = """
            insert into score_conversions(certificate_type, certificate_variant, section_type, raw_score_from, raw_score_to, converted_score, cefr_level, effective_from, source_reference, created_by_user_id)
            select 'IELTS', r."certificateVariant", r."sectionType", r."rawScoreFrom", r."rawScoreTo", r."convertedScore", r."cefrLevel", :day, :source, :actor
            from jsonb_to_recordset(cast(:rows as jsonb)) as r("sectionType" text, "certificateVariant" text, "rawScoreFrom" integer, "rawScoreTo" integer, "convertedScore" numeric, "cefrLevel" text)
            """, nativeQuery = true)
    int insertIeltsTable(@Param("rows") String rows, @Param("day") LocalDate day, @Param("source") String source,
            @Param("actor") UUID actor);

    List<ScoreConversion> findByCertificateType(CertificateType certificateType);
}
