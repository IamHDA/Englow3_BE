package com.englow3.tutor.helper;

import com.englow3.shared.error.BadRequestException;
import com.englow3.shared.storage.PcmWav;

public final class TutorWav {
    public static final int MAX_BYTES = 2_100_000;
    private static final int MAX_SECONDS = 60;

    private TutorWav() {
    }

    public static void validate(byte[] audio) {
        // Tutor voice keeps its own size cap and error code; the WAV rules are the shared ones.
        if (audio == null || audio.length > MAX_BYTES)
            invalid();
        try {
            PcmWav.validate(audio, MAX_SECONDS);
        } catch (BadRequestException notPcm) {
            invalid();
        }
    }

    private static void invalid() {
        throw new BadRequestException("TUTOR_AUDIO_INVALID", "Record WAV PCM audio between 1 and 60 seconds");
    }
}
