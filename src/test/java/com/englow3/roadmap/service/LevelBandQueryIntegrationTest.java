package com.englow3.roadmap.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.time.Instant;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.simple.JdbcClient;

import com.englow3.roadmap.entity.CefrLevel;
import com.englow3.roadmap.query.LevelBandQuery;
import com.englow3.support.PostgresIntegrationTest;

/** The certificate-less rows of score_conversions that V114 moved the level-check conversions into. */
class LevelBandQueryIntegrationTest extends PostgresIntegrationTest {

    private static final Instant NOW = Instant.now();

    @Autowired
    private JdbcClient jdbc;
    @Autowired
    private LevelBandQuery bands;

    @AfterEach
    void removeRetune() {
        jdbc.sql("delete from score_conversions where certificate_type is null and effective_from >= '2100-01-01'")
                .update();
    }

    private CefrLevel band(String section, String percent) {
        return bands.band(section, new BigDecimal(percent), NOW).orElseThrow();
    }

    @Test
    void readingAndListeningAreConvertedFromTheMovedLevelCheckBands() {
        assertThat(band("READING", "0")).isEqualTo(CefrLevel.A1);
        assertThat(band("READING", "24.99")).isEqualTo(CefrLevel.A1);
        assertThat(band("READING", "25")).isEqualTo(CefrLevel.A2);
        assertThat(band("LISTENING", "45")).isEqualTo(CefrLevel.B1);
        assertThat(band("LISTENING", "74.99")).isEqualTo(CefrLevel.B2);
        assertThat(band("LISTENING", "75")).isEqualTo(CefrLevel.C1);
        assertThat(band("READING", "100")).isEqualTo(CefrLevel.C2);
    }

    /** A speaking section's points are the graded band over 9, so band 3.0 is 33.33 percent. */
    @Test
    void speakingIsConvertedFromTheMovedSpeakingBandsAsAShareOfNine() {
        assertThat(band("SPEAKING", "27.78")).as("band 2.5").isEqualTo(CefrLevel.A1);
        assertThat(band("SPEAKING", "33.33")).as("band 3.0").isEqualTo(CefrLevel.A2);
        assertThat(band("SPEAKING", "44.44")).as("band 4.0").isEqualTo(CefrLevel.B1);
        assertThat(band("SPEAKING", "55.55")).as("band 5.0").isEqualTo(CefrLevel.B1);
        assertThat(band("SPEAKING", "61.11")).as("band 5.5").isEqualTo(CefrLevel.B2);
        assertThat(band("SPEAKING", "77.77")).as("band 7.0").isEqualTo(CefrLevel.C1);
        assertThat(band("SPEAKING", "94.44")).as("band 8.5").isEqualTo(CefrLevel.C2);
    }

    @Test
    void anUnknownSectionHasNoBand() {
        assertThat(bands.band("WRITING", new BigDecimal("80"), NOW)).isEmpty();
    }

    @Test
    void aLaterSetReplacesTheEarlierOneOnlyFromItsDate() {
        jdbc.sql("""
                insert into score_conversions (section_type, raw_score_from, raw_score_to, converted_score, cefr_level,
                                               effective_from)
                values ('READING', 0, 100, 6, 'C2', '2100-01-01')
                """).update();

        assertThat(bands.band("READING", new BigDecimal("10"), Instant.parse("2101-01-01T00:00:00Z")))
                .contains(CefrLevel.C2);
        assertThat(band("READING", "10")).as("a result scored earlier keeps the old bands").isEqualTo(CefrLevel.A1);
    }

    @Test
    void certificateRowsAreNeverReadAsLevelCheckBands() {
        // IELTS Listening rows share the section type; they have a certificate and must not answer a level check.
        assertThat(jdbc.sql("""
                select count(*) from score_conversions where section_type = 'LISTENING' and certificate_type is not null
                """).query(Integer.class).single()).isPositive();
        assertThat(band("LISTENING", "10")).isEqualTo(CefrLevel.A1);
    }

    @Test
    void aRowWithoutACertificateNeedsASectionAndABand() {
        assertThatThrownBy(() -> jdbc
                .sql("""
                        insert into score_conversions (section_type, raw_score_from, raw_score_to, converted_score, effective_from)
                        values ('READING', 0, 100, 1, '2100-02-01')
                        """)
                .update()).isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc
                .sql("""
                        insert into score_conversions (raw_score_from, raw_score_to, converted_score, cefr_level, effective_from)
                        values (0, 100, 1, 'A1', '2100-02-01')
                        """)
                .update()).isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void theSameFloorOnTheSameDateCannotBeSetTwice() {
        String insert = """
                insert into score_conversions (section_type, raw_score_from, raw_score_to, converted_score, cefr_level,
                                               effective_from)
                values ('READING', 0, 100, 1, 'A1', '2100-03-01')
                """;
        jdbc.sql(insert).update();

        assertThatThrownBy(() -> jdbc.sql(insert).update()).isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void theOldTablesAreLeftInPlaceUntilStepSeven() {
        assertThat(jdbc.sql("select count(*) from level_check_conversions").query(Integer.class).single()).isPositive();
        assertThat(jdbc.sql("select count(*) from speaking_level_conversions").query(Integer.class).single())
                .isPositive();
    }
}
