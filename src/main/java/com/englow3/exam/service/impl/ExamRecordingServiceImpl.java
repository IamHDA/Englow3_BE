package com.englow3.exam.service.impl;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.englow3.exam.dto.result.RecordingTicketResult;
import com.englow3.exam.entity.AttemptSectionResult;
import com.englow3.exam.entity.ExamAttempt;
import com.englow3.exam.entity.QuestionType;
import com.englow3.exam.entity.ResponseTaskType;
import com.englow3.exam.query.ExamGradingQuery;
import com.englow3.exam.query.ExamGradingQuery.GradingQuestion;
import com.englow3.exam.repository.AttemptSectionResultRepository;
import com.englow3.exam.repository.ExamAttemptRepository;
import com.englow3.exam.service.ExamRecordingService;
import com.englow3.shared.error.BadRequestException;
import com.englow3.shared.error.ConflictException;
import com.englow3.shared.error.NotFoundException;
import com.englow3.shared.storage.ObjectStorageClient;
import com.englow3.shared.storage.ObjectStorageClient.StoredObjectMetadata;
import com.englow3.shared.storage.PcmWav;
import com.englow3.user.api.UserDirectory;

import software.amazon.awssdk.services.s3.model.S3Exception;

/**
 * Recordings live in the speaking bucket, the one {@code grading} reads, under two keys per attempt and question: the
 * upload, which is the only key a ticket signs, and the sealed answer, which only sealing writes. Both keys follow from
 * the attempt and question, so nothing is stored and a second ticket reuses the upload key: a learner can leave at most
 * one 10 MB object per question in the bucket, however many tickets they ask for. That is why tickets are not rate
 * limited.
 * <p>
 * Sealing re-uploads over the sealed key, so an invalid second recording discards the earlier sealed one; the learner
 * records again.
 */
@Service
public class ExamRecordingServiceImpl implements ExamRecordingService {

    private static final Logger log = LoggerFactory.getLogger(ExamRecordingServiceImpl.class);

    static final String RECORDING_CONTENT_TYPE = "audio/wav";
    /** Playback links are for listening now; the result screen asks again when it reloads. */
    private static final Duration PLAYBACK_URL_TTL = Duration.ofMinutes(10);

    private final ExamAttemptRepository attemptRepo;
    private final AttemptSectionResultRepository sectionResultRepo;
    private final ExamGradingQuery gradingQuery;
    private final UserDirectory userDirectory;
    private final ObjectStorageClient storage;
    private final Clock clock;
    private final String speakingBucket;
    private final Duration uploadUrlTtl;

    public ExamRecordingServiceImpl(ExamAttemptRepository attemptRepo, AttemptSectionResultRepository sectionResultRepo,
            ExamGradingQuery gradingQuery, UserDirectory userDirectory, ObjectStorageClient storage, Clock clock,
            @Value("${app.storage.speaking-bucket}") String speakingBucket,
            @Value("${app.storage.speaking-upload-url-ttl:PT15M}") Duration uploadUrlTtl) {
        this.attemptRepo = attemptRepo;
        this.sectionResultRepo = sectionResultRepo;
        this.gradingQuery = gradingQuery;
        this.userDirectory = userDirectory;
        this.storage = storage;
        this.clock = clock;
        this.speakingBucket = speakingBucket;
        this.uploadUrlTtl = uploadUrlTtl;
    }

    @Transactional(readOnly = true)
    public RecordingTicketResult issueTicket(UUID attemptId, UUID questionId, long contentLength) {
        ExamAttempt attempt = requireOwnedAttempt(attemptId);
        if (contentLength < PcmWav.MIN_FILE_BYTES || contentLength > PcmWav.MAX_FILE_BYTES) {
            throw new BadRequestException("RECORDING_INVALID", "Upload WAV audio between %d bytes and %d MB"
                    .formatted(PcmWav.MIN_FILE_BYTES, PcmWav.MAX_FILE_BYTES / (1024 * 1024)));
        }
        GradingQuestion question = gradingQuery.load(attempt).stream()
                .filter(candidate -> candidate.id().equals(questionId)).findFirst()
                .orElseThrow(() -> new BadRequestException("QUESTION_NOT_IN_EXAM",
                        "Question %s is not part of this attempt".formatted(questionId)));
        if (question.questionType() != QuestionType.SPOKEN_RESPONSE) {
            throw new BadRequestException("QUESTION_NOT_SPOKEN", "Only a spoken response question takes a recording");
        }
        AttemptSectionResult section = requireSection(attemptId, question);
        Instant now = clock.instant();
        attempt.requireSectionOpen(section, now);
        // The URL stops working with the section's clock, so nothing can be uploaded once time is up.
        Duration remaining = Duration.between(now, section.getExpiresAt());
        Duration lifetime = remaining.compareTo(uploadUrlTtl) < 0 ? remaining : uploadUrlTtl;

        String uploadUrl = storage.presignPut(speakingBucket, uploadKey(attemptId, questionId), RECORDING_CONTENT_TYPE,
                contentLength, lifetime).toString();
        return new RecordingTicketResult(questionId, uploadUrl, RECORDING_CONTENT_TYPE, contentLength,
                maximumSeconds(question), now.plus(lifetime));
    }

    public void seal(UUID attemptId, UUID questionId) {
        ExamAttempt attempt = requireOwnedAttempt(attemptId);
        GradingQuestion question = gradingQuery.load(attempt).stream()
                .filter(candidate -> candidate.id().equals(questionId)
                        && candidate.questionType() == QuestionType.SPOKEN_RESPONSE)
                .findFirst().orElseThrow(() -> recordingNotFound(questionId));
        AttemptSectionResult section = requireSection(attemptId, question);
        Optional<StoredObjectMetadata> upload = metadata(uploadKey(attemptId, questionId));
        if (upload.isPresent()) {
            // Only an open section takes a new recording; once sealed, asking again is harmless at any time.
            attempt.requireSectionOpen(section, clock.instant());
        }
        seal(attemptId, question, upload).orElseThrow(() -> recordingNotFound(questionId));
    }

    public String sealRecording(UUID attemptId, GradingQuestion question) {
        return seal(attemptId, question, metadata(uploadKey(attemptId, question.id()))).orElseThrow(
                () -> new ConflictException("RECORDING_MISSING", "Record and upload your answer before handing it in"));
    }

    public String playbackUrl(String sealedKey) {
        return storage.presignGet(speakingBucket, sealedKey, PLAYBACK_URL_TTL).toString();
    }

    /** The sealed key, or empty when there is neither an upload nor a sealed recording. */
    private Optional<String> seal(UUID attemptId, GradingQuestion question, Optional<StoredObjectMetadata> upload) {
        String uploadKey = uploadKey(attemptId, question.id());
        String sealedKey = sealedKey(attemptId, question.id());
        if (upload.isEmpty()) {
            return metadata(sealedKey).isPresent() ? Optional.of(sealedKey) : Optional.empty();
        }
        if (!RECORDING_CONTENT_TYPE.equals(upload.get().contentType())
                || upload.get().contentLength() < PcmWav.MIN_FILE_BYTES
                || upload.get().contentLength() > PcmWav.MAX_FILE_BYTES) {
            throw new BadRequestException("RECORDING_INVALID", "Upload WAV audio between %d bytes and %d MB"
                    .formatted(PcmWav.MIN_FILE_BYTES, PcmWav.MAX_FILE_BYTES / (1024 * 1024)));
        }
        storage.copy(speakingBucket, uploadKey, sealedKey);
        // The copy is what is checked, never the writable upload.
        byte[] sealed = storage.download(speakingBucket, sealedKey);
        try {
            if (sealed.length != upload.get().contentLength()) {
                throw new BadRequestException("RECORDING_INVALID", "The recording changed while it was being sealed");
            }
            PcmWav.validate(sealed, maximumSeconds(question));
        } catch (BadRequestException invalid) {
            remove(sealedKey);
            throw invalid;
        }
        remove(uploadKey);
        return Optional.of(sealedKey);
    }

    private static int maximumSeconds(GradingQuestion question) {
        ResponseTaskType taskType = question.taskType();
        return taskType == null ? 180 : taskType.maximumRecordingSeconds();
    }

    private ExamAttempt requireOwnedAttempt(UUID attemptId) {
        UUID userId = userDirectory.requireCurrentUserId();
        return attemptRepo.findById(attemptId).filter(found -> found.getUserId().equals(userId)).orElseThrow(
                () -> new NotFoundException("ATTEMPT_NOT_FOUND", "No exam attempt with id %s".formatted(attemptId)));
    }

    private AttemptSectionResult requireSection(UUID attemptId, GradingQuestion question) {
        return sectionResultRepo.findByExamAttemptId(attemptId).stream()
                .filter(candidate -> candidate.getSectionType() == question.sectionType()).findFirst()
                .orElseThrow(() -> new NotFoundException("SECTION_NOT_FOUND",
                        "This attempt has no %s section".formatted(question.sectionType())));
    }

    private static NotFoundException recordingNotFound(UUID questionId) {
        return new NotFoundException("RECORDING_NOT_FOUND", "No recording for question %s".formatted(questionId));
    }

    private Optional<StoredObjectMetadata> metadata(String key) {
        try {
            return Optional.of(storage.metadata(speakingBucket, key));
        } catch (S3Exception e) {
            if (e.statusCode() == 404) {
                return Optional.empty();
            }
            throw e;
        }
    }

    /** Best effort: a copy left behind is a second copy of the learner's voice, but the next seal repeats the copy. */
    private void remove(String key) {
        try {
            storage.delete(speakingBucket, key);
        } catch (RuntimeException e) {
            log.warn("Could not remove a recording object", e);
        }
    }

    private static String uploadKey(UUID attemptId, UUID questionId) {
        return "exam-recordings/%s/%s/upload.wav".formatted(attemptId, questionId);
    }

    private static String sealedKey(UUID attemptId, UUID questionId) {
        return "exam-recordings/%s/%s/answer.wav".formatted(attemptId, questionId);
    }
}
