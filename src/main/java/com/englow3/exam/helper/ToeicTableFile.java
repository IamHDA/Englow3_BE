package com.englow3.exam.helper;

import java.util.List;
import com.englow3.exam.dto.command.ConfigureToeicScoresCommand;

/** A TOEIC table file, read by {@link ScoreTableFile}; refusals carry TOEIC_FILE_INVALID. */
public final class ToeicTableFile {
    public static final long MAX_BYTES = ScoreTableFile.MAX_BYTES;

    private ToeicTableFile() {
    }

    public static List<ConfigureToeicScoresCommand.Row> read(String filename, byte[] bytes) {
        return ScoreTableFile.read(filename, bytes, "TOEIC_FILE_INVALID", false).stream()
                .map(l -> new ConfigureToeicScoresCommand.Row(l.sectionType(), l.rawScoreFrom(), l.rawScoreTo(),
                        l.convertedScore()))
                .toList();
    }
}
