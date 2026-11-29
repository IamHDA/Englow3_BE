package com.englow3.exam.service.impl;

import java.time.Clock;
import java.time.Duration;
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
import com.englow3.exam.query.ExamGradingQuery;
import com.englow3.exam.query.ExamGradingQuery.GradingQuestion;
import com.englow3.exam.repository.AttemptSectionResultRepository;
import com.englow3.exam.repository.ExamAttemptRepository;
import com.englow3.exam.service.ExamRecordingService;
import com.englow3.shared.error.BadRequestException;
import com.englow3.shared.error.ConflictException;
import com.englow3.shared.error.NotFoundException;
import com.englow3.shared.storage.AudioFileHeader;
import com.englow3.shared.storage.ObjectStorageClient;
import com.englow3.shared.storage.ObjectStorageClient.StoredObjectMetadata;
import com.englow3.user.api.UserDirectory;

import software.amazon.awssdk.services.s3.model.S3Exception;

/**
 * Recordings live in the speaking bucket, the one {@code grading} reads, under two keys per attempt and question: the
 * upload, which is the only key a ticket signs, and the sealed answer, which only {@link #sealRecording} writes. Both
 * keys follow from the attempt and question, so nothing is stored and a second ticket reuses the upload key: a learner
 * can leave at most one 10 MB object per question in the bucket, however many tickets they ask for.
 */
@Service
public class ExamRecordingServiceImpl implements ExamRecordingService {

    private static final Logger log = LoggerFactory.getLogger(ExamRecordingServiceImpl.class);

    /** The limits assessment applies to a Speaking recording. */
    static final String RECORDING_CONTENT_TYPE = "audio/wav";
    static final long MIN_RECORDING_BYTES = 45;
    static final long MAX_RECORDING_BYTES = 10L * 1024 * 1024;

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
    public RecordingTicketResult issueTicket(UUID attemptId, UUID questionId, String contentType, long contentLength) {
        UUID userId = userDirectory.requireCurrentUserId();
        ExamAttempt attempt = attemptRepo.findById(attemptId).filter(found -> found.getUserId().equals(userId))
                .orElseThrow(() -> new NotFoundException("EXAM_ATTEMPT_NOT_FOUND",
                        "No exam attempt with id %s".formatted(attemptId)));
        requireAcceptedRecording(contentType, contentLength);
        GradingQuestion question = gradingQuery.load(attempt.getExamId()).stream()
                .filter(candidate -> candidate.id().equals(questionId)).findFirst()
                .orElseThrow(() -> new BadRequestException("QUESTION_NOT_IN_EXAM",
                        "Question %s is not part of this exam".formatted(questionId)));
        if (question.questionType() != QuestionType.SPOKEN_RESPONSE) {
            throw new BadRequestException("QUESTION_NOT_SPOKEN", "Only a spoken response question takes a recording");
        }
        AttemptSectionResult section = sectionResultRepo.findByExamAttemptId(attemptId).stream()
                .filter(candidate -> candidate.getSectionType() == question.sectionType()).findFirst()
                .orElseThrow(() -> new NotFoundException("ATTEMPT_SECTION_NOT_FOUND",
                        "This attempt has no %s section".formatted(question.sectionType())));
        var now = clock.instant();
        attempt.requireSectionOpen(section, now);
        // The URL stops working with the section's clock, so nothing can be uploaded once time is up.
        Duration remaining = Duration.between(now, section.getExpiresAt());
        Duration lifetime = remaining.compareTo(uploadUrlTtl) < 0 ? remaining : uploadUrlTtl;

        String uploadUrl = storage
                .presignPut(speakingBucket, uploadKey(attemptId, questionId), contentType, contentLength, lifetime)
                .toString();
        return new RecordingTicketResult(uploadUrl, lifetime.getSeconds());
    }

    public String sealRecording(UUID attemptId, UUID questionId) {
        String uploadKey = uploadKey(attemptId, questionId);
        String sealedKey = sealedKey(attemptId, questionId);
        Optional<StoredObjectMetadata> upload = metadata(uploadKey);
        if (upload.isEmpty()) {
            if (metadata(sealedKey).isPresent()) {
                return sealedKey;
            }
            throw new ConflictException("RECORDING_MISSING", "Record and upload your answer before handing it in");
        }
        requireAcceptedRecording(upload.get().contentType(), upload.get().contentLength());
        storage.copy(speakingBucket, uploadKey, sealedKey);
        byte[] sealed = storage.download(speakingBucket, sealedKey);
        if (sealed.length != upload.get().contentLength() || !AudioFileHeader.matches(sealed, RECORDING_CONTENT_TYPE)) {
            remove(sealedKey);
            throw new BadRequestException("RECORDING_INVALID",
                    "The recording is not WAV audio, or changed while it was being handed in");
        }
        remove(uploadKey);
        return sealedKey;
    }

    private static void requireAcceptedRecording(String contentType, long contentLength) {
        if (!RECORDING_CONTENT_TYPE.equals(contentType) || contentLength < MIN_RECORDING_BYTES
                || contentLength > MAX_RECORDING_BYTES) {
            throw new BadRequestException("RECORDING_INVALID", "Upload WAV audio between %d bytes and %d MB"
                    .formatted(MIN_RECORDING_BYTES, MAX_RECORDING_BYTES / (1024 * 1024)));
        }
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
