package com.englow3.tutor.helper;

import java.util.Set;

import com.englow3.shared.error.BadRequestException;

/** The tutor's learning modes: which one a request or a stored conversation means, and how it steers a reply. */
public final class TutorModes {

    private static final Set<String> MODES = Set.of("GENERAL", "CORRECTION", "CONVERSATION", "PRACTICE");

    private TutorModes() {
    }

    /** A conversation's stored topic as a mode; a topic saved before modes existed reads as GENERAL. */
    public static String saved(String value) {
        return MODES.contains(value == null ? "" : value) ? value : "GENERAL";
    }

    /** The mode a request asks for; the old topic names still map to GENERAL. */
    public static String requested(String value) {
        if (value == null)
            return "GENERAL";
        return switch (value) {
            case "GENERAL", "CORRECTION", "CONVERSATION", "PRACTICE" -> value;
            case "grammar", "vocabulary", "pronunciation" -> "GENERAL";
            default -> throw new BadRequestException("TUTOR_MODE_INVALID", "Choose a supported learning mode");
        };
    }

    public static String instruction(String mode) {
        return switch (mode) {
            case "CORRECTION" ->
                    "Show the original, a corrected version, and concise reasons. Do not silently change the learner's meaning.";
            case "CONVERSATION" ->
                    "Practise a realistic conversation. Stay in the requested role. Ask one follow-up at a time; give gentle corrections.";
            case "PRACTICE" ->
                    "Give one short English exercise at a time. Wait for the learner to answer before revealing the solution, then explain it.";
            default -> "Explain clearly with a brief English example, and offer one practical next step when useful.";
        };
    }
}
