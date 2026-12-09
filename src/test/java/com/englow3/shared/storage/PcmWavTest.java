package com.englow3.shared.storage;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.function.Consumer;

import org.junit.jupiter.api.Test;

import com.englow3.shared.error.BadRequestException;

class PcmWavTest {

    /** A valid file of {@code seconds} of audio; the header's own fields are at the offsets of a plain 44-byte WAV. */
    static byte[] wav(int seconds) {
        var b = ByteBuffer.allocate(44 + seconds * 32000).order(ByteOrder.LITTLE_ENDIAN);
        b.put("RIFF".getBytes(StandardCharsets.US_ASCII)).putInt(b.capacity() - 8)
                .put("WAVEfmt ".getBytes(StandardCharsets.US_ASCII));
        b.putInt(16).putShort((short) 1).putShort((short) 1).putInt(16000).putInt(32000).putShort((short) 2)
                .putShort((short) 16);
        b.put("data".getBytes(StandardCharsets.US_ASCII)).putInt(seconds * 32000);
        return b.array();
    }

    private static byte[] with(byte[] audio, Consumer<ByteBuffer> change) {
        change.accept(ByteBuffer.wrap(audio).order(ByteOrder.LITTLE_ENDIAN));
        return audio;
    }

    private static void assertInvalid(byte[] audio, int maximumSeconds) {
        assertThatThrownBy(() -> PcmWav.validate(audio, maximumSeconds)).isInstanceOf(BadRequestException.class)
                .extracting(e -> ((BadRequestException) e).getCode()).isEqualTo("RECORDING_INVALID");
    }

    @Test
    void acceptsAFileFromOneSecondUpToTheLimitPlusOneSecondOfSlack() {
        assertThatCode(() -> PcmWav.validate(wav(1), 120)).doesNotThrowAnyException();
        assertThatCode(() -> PcmWav.validate(wav(120), 120)).doesNotThrowAnyException();
        assertThatCode(() -> PcmWav.validate(wav(121), 120)).doesNotThrowAnyException();
    }

    @Test
    void refusesALongerRecordingAndAFileUnderOneSecond() {
        assertInvalid(wav(122), 120);
        var tooShort = ByteBuffer.allocate(44 + 31998).order(ByteOrder.LITTLE_ENDIAN);
        tooShort.put(wav(1), 0, 44).putInt(4, 44 + 31998 - 8).putInt(40, 31998);
        assertInvalid(tooShort.array(), 120);
    }

    @Test
    void refusesAFileThatIsNotRiffWave() {
        assertInvalid(with(wav(1), b -> b.put(0, (byte) 'X')), 120);
        assertInvalid(with(wav(1), b -> b.put(8, (byte) 'X')), 120);
        assertInvalid(new byte[40000], 120);
        assertInvalid(new byte[10], 120);
    }

    @Test
    void refusesARiffSizeThatDoesNotMatchTheFileLength() {
        assertInvalid(with(wav(1), b -> b.putInt(4, 1000)), 120);
    }

    @Test
    void refusesAnyFormatThatIsNotSixteenKilohertzMonoSixteenBitPcm() {
        assertInvalid(with(wav(1), b -> b.putShort(20, (short) 3)), 120); // not PCM
        assertInvalid(with(wav(1), b -> b.putShort(22, (short) 2)), 120); // stereo
        assertInvalid(with(wav(1), b -> b.putInt(24, 44100)), 120); // sample rate
        assertInvalid(with(wav(1), b -> b.putInt(28, 88200)), 120); // bytes per second
        assertInvalid(with(wav(1), b -> b.putShort(32, (short) 4)), 120); // block align
        assertInvalid(with(wav(1), b -> b.putShort(34, (short) 8)), 120); // bits per sample
    }

    @Test
    void refusesADataChunkOfHalfASampleOrOneThatRunsPastTheFile() {
        assertInvalid(with(wav(1), b -> b.putInt(40, 32001)), 120);
        assertInvalid(with(wav(1), b -> b.putInt(40, 40000)), 120);
    }

    @Test
    void refusesAFileWithoutAFormatChunkOrWithTwo() {
        assertInvalid(with(wav(1), b -> b.put(12, (byte) 'x')), 120);
        // Two format chunks: the data chunk's tag turned into a second "fmt " one leaves no data chunk at all.
        assertInvalid(
                with(wav(1), b -> b.put(36, (byte) 'f').put(37, (byte) 'm').put(38, (byte) 't').put(39, (byte) ' ')),
                120);
    }

    @Test
    void refusesAFileWithoutADataChunkOrWithTwo() {
        assertInvalid(with(wav(1), b -> b.put(36, (byte) 'x')), 120);
        // A second data chunk after the first: the file's length and RIFF size grow by the extra chunk.
        byte[] first = wav(1);
        var twice = ByteBuffer.allocate(first.length + 8 + 2).order(ByteOrder.LITTLE_ENDIAN);
        twice.put(first).put("data".getBytes(StandardCharsets.US_ASCII)).putInt(2).putShort((short) 0);
        twice.putInt(4, twice.capacity() - 8);
        assertInvalid(twice.array(), 120);
    }

    @Test
    void refusesFilesOutsideTheSizeLimits() {
        assertInvalid(new byte[(int) PcmWav.MIN_FILE_BYTES - 1], 120);
        assertThat(PcmWav.MAX_FILE_BYTES).isEqualTo(10_485_760);
        assertInvalid(new byte[(int) PcmWav.MAX_FILE_BYTES + 1], 120);
        assertInvalid(null, 120);
    }
}
