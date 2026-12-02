package com.englow3.exam.service;

import java.util.UUID;

import com.englow3.exam.dto.result.RecordingTicketResult;
import com.englow3.exam.query.ExamGradingQuery.GradingQuestion;

/**
 * The recording of a spoken answer. The learner uploads it straight to object storage while the section is open and
 * seals it from the screen; the section hand-in seals whatever is still unsealed. There is one recording per question,
 * so the upload id the client sees is the question's id.
 */
public interface ExamRecordingService {

    /**
     * Where to PUT the recording of a SPOKEN_RESPONSE question of the caller's own attempt, while the question's
     * section is open and on its clock. There is one upload object per attempt and question, so a second ticket
     * replaces the earlier upload instead of adding to it.
     *
     * @throws com.englow3.shared.error.BadRequestException
     *             RECORDING_INVALID when the length is outside what a recording may be
     */
    RecordingTicketResult issueTicket(UUID attemptId, UUID questionId, long contentLength);

    /**
     * Checks what was uploaded for a question of the caller's own attempt and freezes it under the sealed key, so the
     * screen knows the recording is safe before the section is handed in. Sealing again once sealed changes nothing.
     * Does storage I/O, so it runs outside any transaction.
     *
     * @throws com.englow3.shared.error.NotFoundException
     *             RECORDING_NOT_FOUND when the id is no spoken question of the attempt, or when there is neither an
     *             upload nor a sealed recording
     * @throws com.englow3.shared.error.BadRequestException
     *             RECORDING_INVALID when the upload is not a usable WAV file
     */
    void seal(UUID attemptId, UUID questionId);

    /**
     * Freezes the question's recording for hand-in and returns the key it now lives under in the speaking bucket. The
     * upload is checked (it exists, a PCM WAV file within the question's time limit) and copied to a key no ticket
     * signs, so a later upload cannot change what was handed in. Calling it again once the upload has been removed
     * returns the same key.
     * <p>
     * It does no authorization and no state check: the hand-in has already established that the caller owns the attempt
     * and that the section is still open, and must not call it for a section already handed in. It does slow storage
     * calls, so it runs outside any transaction.
     *
     * @throws com.englow3.shared.error.ConflictException
     *             RECORDING_MISSING when there is neither an upload nor a sealed recording
     * @throws com.englow3.shared.error.BadRequestException
     *             RECORDING_INVALID when the upload is not a usable WAV file
     */
    String sealRecording(UUID attemptId, GradingQuestion question);

    /** A short-lived link to listen to a sealed recording, which the learner's own result screen plays. */
    String playbackUrl(String sealedKey);
}
