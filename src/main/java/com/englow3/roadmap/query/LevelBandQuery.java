package com.englow3.roadmap.query;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.function.BiFunction;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

import com.englow3.roadmap.entity.CefrLevel;

import lombok.RequiredArgsConstructor;

@Component
@RequiredArgsConstructor
public class LevelBandQuery {

    private final JdbcClient jdbc;

    public Optional<CefrLevel> band(String sectionType, BigDecimal percent, Instant scoredAt) {
        return jdbc.sql("""
                select cefr_level from score_conversions c
                 where c.certificate_type is null and c.section_type = :section and c.raw_score_from <= :percent
                   and c.effective_from = (select max(effective_from) from score_conversions
                                            where certificate_type is null and section_type = :section
                                              and effective_from <= :on)
                 order by c.raw_score_from desc
                 limit 1
                """).param("section", sectionType).param("percent", percent)
                .param("on", LocalDate.ofInstant(scoredAt, ZoneOffset.UTC)).query(String.class).optional()
                .flatMap(CefrLevel::parse);
    }

    public BiFunction<String, BigDecimal, CefrLevel> asOf(Instant at) {
        return (sectionType, percent) -> band(sectionType, percent, at).orElse(CefrLevel.A1);
    }
}
