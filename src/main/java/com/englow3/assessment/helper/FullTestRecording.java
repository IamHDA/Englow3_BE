package com.englow3.assessment.helper;

/** Legacy full-test policy over the shared PCM decoder. */
public final class FullTestRecording {
    private FullTestRecording() {
    }

    public static void validate(byte[] audio, int seconds) {
        com.englow3.shared.storage.PcmWav.validate(audio, seconds);
    }
}
