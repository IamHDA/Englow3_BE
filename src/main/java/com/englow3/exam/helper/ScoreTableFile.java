package com.englow3.exam.helper;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.apache.poi.ss.usermodel.DataFormatter;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import com.englow3.exam.entity.CertificateVariant;
import com.englow3.exam.entity.SectionType;
import com.englow3.shared.error.BadRequestException;

/**
 * Reads a score conversion table from an .xlsx workbook (first sheet) or a UTF-8 .csv file. The first non-empty row
 * names the columns sectionType, rawScoreFrom, rawScoreTo and convertedScore (English or Vietnamese names, any order),
 * plus certificateVariant when the certificate has variants (IELTS Reading: ACADEMIC or GENERAL). Only the shape of
 * each row is checked here; {@link ToeicScoring} and {@link IeltsScoring} judge the table.
 */
public final class ScoreTableFile {
    public static final long MAX_BYTES = 5L * 1024 * 1024;
    private static final int MAX_ROWS = 1000;
    private static final int MAX_COLUMNS = 32;
    private static final int MAX_REPORTED = 10;

    private enum Column {
        SECTION("sectiontype", "section", "skill", "kynang"),
        FROM("rawscorefrom", "from", "tu", "caudungtu", "socaudungtu"),
        TO("rawscoreto", "to", "den", "caudungden", "socaudungden"),
        SCORE("convertedscore", "score", "band", "diem", "diemquydoi"),
        VARIANT("certificatevariant", "variant", "bienthe", "dangde", "loai");

        private final List<String> names;

        Column(String... names) {
            this.names = List.of(names);
        }
    }

    private static final Map<String, SectionType> SKILLS = Map.of("listening", SectionType.LISTENING, "l",
            SectionType.LISTENING, "nghe", SectionType.LISTENING, "reading", SectionType.READING, "r",
            SectionType.READING, "doc", SectionType.READING);

    private static final Map<String, CertificateVariant> VARIANTS = Map.of("academic", CertificateVariant.ACADEMIC,
            "ac", CertificateVariant.ACADEMIC, "hocthuat", CertificateVariant.ACADEMIC, "general",
            CertificateVariant.GENERAL, "generaltraining", CertificateVariant.GENERAL, "gt", CertificateVariant.GENERAL,
            "tongquat", CertificateVariant.GENERAL);

    /** One row of the file; variant is null when the cell is empty or the file has no such column. */
    public record Line(SectionType sectionType, CertificateVariant variant, int rawScoreFrom, int rawScoreTo,
            BigDecimal convertedScore) {
    }

    private ScoreTableFile() {
    }

    /**
     * @param code
     *            the error code a refusal carries
     * @param variants
     *            whether a certificateVariant column may be read; without it the column is not looked for
     */
    public static List<Line> read(String filename, byte[] bytes, String code, boolean variants) {
        try {
            return lines(filename, bytes, variants);
        } catch (Refused refused) {
            throw new BadRequestException(code, refused.getMessage());
        }
    }

    private static List<Line> lines(String filename, byte[] bytes, boolean variants) {
        // ------------- [1]. The file as rows of text cells -------------
        if (bytes == null || bytes.length == 0)
            throw invalid("No file was uploaded");
        if (bytes.length > MAX_BYTES)
            throw invalid("The file is larger than 5 MiB");
        String name = filename == null ? "" : filename.toLowerCase(Locale.ROOT);
        List<List<String>> cells;
        if (name.endsWith(".csv"))
            cells = csv(bytes);
        else if (name.endsWith(".xlsx"))
            cells = xlsx(bytes);
        else
            throw invalid("Upload an Excel (.xlsx) or CSV (.csv) file");
        // ------------- [2]. Find the columns in the header row; the variant column is optional -------------
        int header = 0;
        while (header < cells.size() && blank(cells.get(header)))
            header++;
        if (header == cells.size())
            throw invalid("The file is empty");
        List<String> names = cells.get(header).stream().map(ScoreTableFile::fold).toList();
        Map<Column, Integer> at = new EnumMap<>(Column.class);
        List<String> missing = new ArrayList<>();
        for (Column column : Column.values()) {
            int index = -1;
            for (int i = 0; i < names.size() && index < 0; i++)
                if (column.names.contains(names.get(i)))
                    index = i;
            if (column == Column.VARIANT) {
                if (variants && index >= 0)
                    at.put(column, index);
            } else if (index < 0)
                missing.add(column.names.getFirst());
            else
                at.put(column, index);
        }
        if (!missing.isEmpty())
            throw invalid("The header row is missing "
                    + String.join(", ", missing.stream().map(ScoreTableFile::camel).toList())
                    + "; use sectionType, rawScoreFrom, rawScoreTo, convertedScore as in the template");
        // ------------- [3]. Each row, reporting every bad cell by its row number -------------
        List<Line> rows = new ArrayList<>();
        List<String> problems = new ArrayList<>();
        for (int i = header + 1; i < cells.size(); i++) {
            List<String> line = cells.get(i);
            if (blank(line))
                continue;
            int number = i + 1;
            String skill = cell(line, at.get(Column.SECTION));
            SectionType section = SKILLS.get(fold(skill));
            if (section == null)
                problems.add("Row " + number + ": skill \"" + skill + "\" is not LISTENING or READING");
            Integer from = whole(cell(line, at.get(Column.FROM)), number, "rawScoreFrom", problems);
            Integer to = whole(cell(line, at.get(Column.TO)), number, "rawScoreTo", problems);
            BigDecimal score = decimal(cell(line, at.get(Column.SCORE)), number, problems);
            String kind = at.containsKey(Column.VARIANT) ? cell(line, at.get(Column.VARIANT)) : "";
            CertificateVariant variant = kind.isEmpty() ? null : VARIANTS.get(fold(kind));
            if (!kind.isEmpty() && variant == null)
                problems.add("Row " + number + ": variant \"" + kind + "\" is not ACADEMIC or GENERAL");
            if (section != null && from != null && to != null && score != null && (kind.isEmpty() || variant != null))
                rows.add(new Line(section, variant, from, to, score));
        }
        if (!problems.isEmpty()) {
            int more = problems.size() - MAX_REPORTED;
            String shown = String.join("; ", problems.subList(0, Math.min(problems.size(), MAX_REPORTED)));
            throw invalid(more > 0 ? shown + "; and " + more + " more" : shown);
        }
        return rows;
    }

    private static List<List<String>> xlsx(byte[] bytes) {
        // POI refuses zip bombs and does not resolve external entities.
        try (XSSFWorkbook workbook = new XSSFWorkbook(new ByteArrayInputStream(bytes))) {
            if (workbook.getNumberOfSheets() == 0)
                throw invalid("The workbook has no sheet");
            Sheet sheet = workbook.getSheetAt(0);
            if (sheet.getLastRowNum() > MAX_ROWS)
                throw invalid("The first sheet has more than " + MAX_ROWS + " rows");
            DataFormatter format = new DataFormatter(Locale.ROOT);
            List<List<String>> cells = new ArrayList<>();
            for (int r = 0; r <= sheet.getLastRowNum(); r++) {
                Row row = sheet.getRow(r);
                List<String> line = new ArrayList<>();
                if (row != null) {
                    if (row.getLastCellNum() > MAX_COLUMNS)
                        throw invalid("The first sheet has more than " + MAX_COLUMNS + " columns");
                    for (int c = 0; c < Math.max(0, row.getLastCellNum()); c++)
                        line.add(format.formatCellValue(row.getCell(c)).strip());
                }
                cells.add(line);
            }
            return cells;
        } catch (IOException | RuntimeException unreadable) {
            if (unreadable instanceof Refused known)
                throw known;
            throw invalid("The workbook could not be read; use an .xlsx file based on the template");
        }
    }

    private static List<List<String>> csv(byte[] bytes) {
        String text;
        try {
            text = StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString();
        } catch (CharacterCodingException notUtf8) {
            throw invalid("The CSV is not UTF-8; save it as CSV UTF-8");
        }
        if (text.startsWith("\uFEFF"))
            text = text.substring(1);
        char delimiter = delimiter(text);
        List<List<String>> rows = new ArrayList<>();
        List<String> row = new ArrayList<>();
        StringBuilder cell = new StringBuilder();
        boolean quoted = false;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (quoted) {
                if (c == '"' && i + 1 < text.length() && text.charAt(i + 1) == '"') {
                    cell.append('"');
                    i++;
                } else if (c == '"')
                    quoted = false;
                else
                    cell.append(c);
            } else if (c == '"' && cell.isEmpty())
                quoted = true;
            else if (c == delimiter) {
                row.add(cell.toString().strip());
                cell.setLength(0);
                if (row.size() > MAX_COLUMNS)
                    throw invalid("The CSV has more than " + MAX_COLUMNS + " columns");
            } else if (c == '\n' || c == '\r') {
                if (c == '\r' && i + 1 < text.length() && text.charAt(i + 1) == '\n')
                    i++;
                row.add(cell.toString().strip());
                cell.setLength(0);
                rows.add(row);
                row = new ArrayList<>();
                if (rows.size() > MAX_ROWS + 1)
                    throw invalid("The CSV has more than " + MAX_ROWS + " rows");
            } else
                cell.append(c);
        }
        if (quoted)
            throw invalid("Row " + (rows.size() + 1) + ": a quoted field is not closed");
        if (!cell.isEmpty() || !row.isEmpty()) {
            row.add(cell.toString().strip());
            rows.add(row);
        }
        return rows;
    }

    /** Excel writes `;` or tab where the locale uses a decimal comma: take the most frequent on the first line. */
    private static char delimiter(String text) {
        int end = text.indexOf('\n');
        String first = end < 0 ? text : text.substring(0, end);
        char best = ',';
        long most = first.chars().filter(c -> c == ',').count();
        for (char candidate : new char[] { ';', '\t' }) {
            long count = first.chars().filter(c -> c == candidate).count();
            if (count > most) {
                most = count;
                best = candidate;
            }
        }
        return best;
    }

    private static Integer whole(String value, int row, String column, List<String> problems) {
        try {
            BigDecimal n = new BigDecimal(value);
            if (n.stripTrailingZeros().scale() <= 0)
                return n.intValueExact();
        } catch (NumberFormatException | ArithmeticException notWhole) {
            // reported below
        }
        problems.add("Row " + row + ": " + column
                + (value.isEmpty() ? " is missing" : " \"" + value + "\" is not a whole number"));
        return null;
    }

    private static BigDecimal decimal(String value, int row, List<String> problems) {
        try {
            return new BigDecimal(value);
        } catch (NumberFormatException notNumber) {
            problems.add("Row " + row + ": convertedScore"
                    + (value.isEmpty() ? " is missing" : " \"" + value + "\" is not a number"));
            return null;
        }
    }

    private static String cell(List<String> line, int index) {
        return index < line.size() ? line.get(index).strip() : "";
    }

    private static boolean blank(List<String> line) {
        return line.stream().allMatch(String::isBlank);
    }

    private static String fold(String value) {
        return Normalizer.normalize(value, Normalizer.Form.NFD).replaceAll("\\p{M}", "").replace('đ', 'd')
                .replace('Đ', 'd').toLowerCase(Locale.ROOT).replaceAll("[\\s_\\-/.()]", "");
    }

    private static String camel(String folded) {
        return switch (folded) {
            case "sectiontype" -> "sectionType";
            case "rawscorefrom" -> "rawScoreFrom";
            case "rawscoreto" -> "rawScoreTo";
            case "certificatevariant" -> "certificateVariant";
            default -> "convertedScore";
        };
    }

    private static Refused invalid(String message) {
        return new Refused(message);
    }

    /** A refusal before the caller's error code is known. */
    private static final class Refused extends RuntimeException {
        Refused(String message) {
            super(message, null, false, false);
        }
    }
}
