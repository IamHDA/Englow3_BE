package com.englow3.exam.dto.command;

import java.time.LocalDate;

/** A TOEIC table uploaded as an .xlsx or .csv file instead of typed as JSON. */
public record ImportToeicScoresCommand(LocalDate effectiveFrom, String sourceReference, String filename,
        byte[] content) {
}
