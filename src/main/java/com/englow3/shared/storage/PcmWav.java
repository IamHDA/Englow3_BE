package com.englow3.shared.storage;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;

import com.englow3.shared.error.BadRequestException;

public final class PcmWav {

    public static final long MIN_FILE_BYTES = 32_044;
    public static final long MAX_FILE_BYTES = 10L * 1024 * 1024;
    private static final int BYTES_PER_SECOND = 32_000;

    private PcmWav() {
    }

    public static void validate(byte[] audio, int maximumSeconds) {
        // ------------- [1]. A RIFF/WAVE file of an accepted size whose header length matches -------------
        if (audio == null || audio.length < MIN_FILE_BYTES || audio.length > MAX_FILE_BYTES
                || !tag(audio, 0).equals("RIFF") || !tag(audio, 8).equals("WAVE")) {
            invalid();
        }
        var buffer = ByteBuffer.wrap(audio).order(ByteOrder.LITTLE_ENDIAN);
        if (Integer.toUnsignedLong(buffer.getInt(4)) != audio.length - 8) {
            invalid();
        }
        // ------------- [2]. Walk the chunks: exactly one 16 kHz mono 16-bit PCM format chunk and one data chunk
        // -------------
        boolean format = false;
        long dataBytes = -1;
        for (int offset = 12; offset + 8 <= audio.length;) {
            long length = Integer.toUnsignedLong(buffer.getInt(offset + 4));
            if (length > audio.length - offset - 8) {
                invalid();
            }
            if (tag(audio, offset).equals("fmt ")) {
                if (format || length < 16 || buffer.getShort(offset + 8) != 1 || buffer.getShort(offset + 10) != 1
                        || buffer.getInt(offset + 12) != 16_000 || buffer.getInt(offset + 16) != BYTES_PER_SECOND
                        || buffer.getShort(offset + 20) != 2 || buffer.getShort(offset + 22) != 16) {
                    invalid();
                }
                format = true;
            }
            if (tag(audio, offset).equals("data")) {
                if (dataBytes >= 0 || length % 2 != 0) {
                    invalid();
                }
                dataBytes = length;
            }
            offset += 8 + (int) length + (int) (length % 2);
        }
        // ------------- [3]. At least a second of sound, and no longer than allowed -------------
        if (!format || dataBytes < BYTES_PER_SECOND || dataBytes > (maximumSeconds + 1L) * BYTES_PER_SECOND) {
            invalid();
        }
    }

    private static String tag(byte[] audio, int offset) {
        return new String(audio, offset, 4, StandardCharsets.US_ASCII);
    }

    private static void invalid() {
        throw new BadRequestException("RECORDING_INVALID",
                "Record PCM WAV audio (16 kHz, mono, 16-bit) within the time limit of the question");
    }
}
