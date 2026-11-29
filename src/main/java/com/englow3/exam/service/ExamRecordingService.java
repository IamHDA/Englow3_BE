package com.englow3.exam.service;

import java.util.UUID;

import com.englow3.exam.dto.result.RecordingTicketResult;

/**
 * The recording of a spoken answer. The learner uploads it straight to object storage while the section is open; it is
 * only handed in, and sealed, with the section.
 */
public interface ExamRecordingService {

    /**
     * Where to PUT the recording of a SPOKEN_RESPONSE question of the caller's own attempt, while the question's
     * section is open and on its clock. There is one upload object per attempt and question, so a second ticket
     * replaces the earlier upload instead of adding to it.
     */
    RecordingTicketResult issueTicket(UUID attemptId, UUID questionId, String contentType, long contentLength);

    /**
     * Freezes the question's recording for hand-in and returns the key it now lives under in the speaking bucket. The
     * upload is checked (it exists, WAV, within the size limits) and copied to a key no ticket signs, so a later upload
     * cannot change what was handed in. Calling it again once the upload has been removed returns the same key.
     * <p>
     * It does no authorization and no state check: the hand-in has already established that the caller owns the attempt
     * and that the section is still open, and must not call it for a section already handed in. It does slow storage
     * calls, so it runs outside any transaction.
     *
     * @throws com.englow3.shared.error.ConflictException
     *             RECORDING_MISSING when there is neither an upload nor a sealed recording
     * @throws com.englow3.shared.error.BadRequestException
     *             RECORDING_INVALID when the upload is not a WAV file within the limits
     */
    String sealRecording(UUID attemptId, UUID questionId);
}
