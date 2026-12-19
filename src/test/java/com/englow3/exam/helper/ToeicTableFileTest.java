package com.englow3.exam.helper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;

import com.englow3.exam.dto.command.ConfigureToeicScoresCommand;
import com.englow3.exam.entity.CertificateVariant;
import com.englow3.exam.entity.SectionType;
import com.englow3.shared.error.BadRequestException;

class ToeicTableFileTest {

    private static byte[] csv(String text) {
        return text.getBytes(StandardCharsets.UTF_8);
    }

    /** One row per correct count and skill, each answer worth more than the last: a table the backend accepts. */
    private static List<Object[]> fullTable() {
        List<Object[]> rows = new ArrayList<>();
        for (String skill : List.of("LISTENING", "READING"))
            for (int n = 0; n <= 100; n++)
                rows.add(new Object[] { skill, n, n, 5 + (n * 490 / 100) / 5 * 5 });
        return rows;
    }

    private static byte[] xlsx(List<Object[]> rows) throws IOException {
        try (XSSFWorkbook workbook = new XSSFWorkbook();
                ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            Sheet sheet = workbook.createSheet("toeic");
            Row header = sheet.createRow(0);
            String[] names = { "sectionType", "rawScoreFrom", "rawScoreTo", "convertedScore" };
            for (int c = 0; c < names.length; c++)
                header.createCell(c).setCellValue(names[c]);
            for (int r = 0; r < rows.size(); r++) {
                Row row = sheet.createRow(r + 1);
                row.createCell(0).setCellValue((String) rows.get(r)[0]);
                for (int c = 1; c < 4; c++)
                    row.createCell(c).setCellValue(((Integer) rows.get(r)[c]).doubleValue());
            }
            workbook.write(out);
            return out.toByteArray();
        }
    }

    @Test
    void readsAnExcelCsvWithBomSemicolonsAndVietnameseHeaders() {
        List<ConfigureToeicScoresCommand.Row> rows = ToeicTableFile.read("Bang.CSV",
                csv("\uFEFFĐiểm quy đổi;Kỹ năng;Từ;Đến\r\n5;Nghe;0;50\r\n\r\n250;listening;51;100\r\n5;Đọc;0;100\r\n"));

        assertThat(rows).containsExactly(
                new ConfigureToeicScoresCommand.Row(SectionType.LISTENING, 0, 50, new BigDecimal("5")),
                new ConfigureToeicScoresCommand.Row(SectionType.LISTENING, 51, 100, new BigDecimal("250")),
                new ConfigureToeicScoresCommand.Row(SectionType.READING, 0, 100, new BigDecimal("5")));
    }

    @Test
    void readsTheFirstSheetOfAWorkbookAndTheTableIsComplete() throws IOException {
        List<ConfigureToeicScoresCommand.Row> rows = ToeicTableFile.read("toeic.xlsx", xlsx(fullTable()));

        assertThat(rows).hasSize(202);
        assertThat(rows.getFirst())
                .isEqualTo(new ConfigureToeicScoresCommand.Row(SectionType.LISTENING, 0, 0, new BigDecimal("5")));
        ToeicScoring.requireCompleteTable(rows);
    }

    @Test
    void namesEveryBadCellByItsRow() {
        assertThatThrownBy(() -> ToeicTableFile.read("t.csv",
                csv("sectionType,rawScoreFrom,rawScoreTo,convertedScore\nSPEAKING,0,9,5\nREADING,1.5,9,\n")))
                        .isInstanceOf(BadRequestException.class)
                        .hasFieldOrPropertyWithValue("code", "TOEIC_FILE_INVALID")
                        .hasMessage("Row 2: skill \"SPEAKING\" is not LISTENING or READING; "
                                + "Row 3: rawScoreFrom \"1.5\" is not a whole number; Row 3: convertedScore is missing");
    }

    @Test
    void refusesAMissingColumnAnUnknownTypeAndAnUnreadableFile() {
        assertThatThrownBy(() -> ToeicTableFile.read("t.csv", csv("skill,from,to\nL,0,100\n")))
                .hasMessageStartingWith("The header row is missing convertedScore");
        assertThatThrownBy(() -> ToeicTableFile.read("t.xls", csv("x")))
                .hasMessage("Upload an Excel (.xlsx) or CSV (.csv) file");
        assertThatThrownBy(() -> ToeicTableFile.read("t.xlsx", csv("not a zip")))
                .hasMessageStartingWith("The workbook could not be read");
        assertThatThrownBy(() -> ToeicTableFile.read("t.csv", new byte[] { (byte) 0xC3, 0x28 }))
                .hasMessageStartingWith("The CSV is not UTF-8");
    }

    @Test
    void readsAnIeltsFileWithAnOptionalVariantColumn() {
        List<ScoreTableFile.Line> lines = ScoreTableFile.read("ielts.csv",
                csv("sectionType,certificateVariant,rawScoreFrom,rawScoreTo,convertedScore\nLISTENING,,0,40,6.5\n"
                        + "READING,Academic,0,40,7\nĐọc,General Training,0,40,7.5\n"),
                "IELTS_FILE_INVALID", true);
        assertThat(lines).containsExactly(
                new ScoreTableFile.Line(SectionType.LISTENING, null, 0, 40, new BigDecimal("6.5")),
                new ScoreTableFile.Line(SectionType.READING, CertificateVariant.ACADEMIC, 0, 40, new BigDecimal("7")),
                new ScoreTableFile.Line(SectionType.READING, CertificateVariant.GENERAL, 0, 40, new BigDecimal("7.5")));
        assertThatThrownBy(() -> ScoreTableFile.read("ielts.csv",
                csv("sectionType,variant,from,to,band\nREADING,Business,0,40,7\n"), "IELTS_FILE_INVALID", true))
                        .isInstanceOf(BadRequestException.class).hasMessageContaining("Row 2: variant \"Business\"")
                        .hasFieldOrPropertyWithValue("code", "IELTS_FILE_INVALID");
    }
}
