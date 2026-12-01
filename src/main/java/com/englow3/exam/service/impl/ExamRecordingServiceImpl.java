package com.englow3.exam.service.impl;

import java.time.*;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import com.englow3.exam.service.ExamRecordingService;
import com.englow3.exam.repository.ExamAttemptRepository;
import com.englow3.exam.entity.ExamAttemptStatus;
import com.englow3.shared.storage.ObjectStorageClient;
import com.englow3.shared.storage.PcmWav;
import com.englow3.shared.error.*;
import com.englow3.user.api.UserDirectory;
import lombok.extern.slf4j.Slf4j;

@Service
@Slf4j
public class ExamRecordingServiceImpl implements ExamRecordingService {
    private final JdbcClient jdbc;
    private final ObjectStorageClient storage;
    private final ExamAttemptRepository attempts;
    private final UserDirectory users;
    private final Clock clock;
    private final TransactionTemplate tx;
    private final String bucket;

    public ExamRecordingServiceImpl(JdbcClient jdbc, ObjectStorageClient storage, ExamAttemptRepository attempts,
            UserDirectory users, Clock clock, PlatformTransactionManager manager,
            @Value("${app.storage.speaking-bucket:speaking}") String bucket) {
        this.jdbc = jdbc;
        this.storage = storage;
        this.attempts = attempts;
        this.users = users;
        this.clock = clock;
        this.tx = new TransactionTemplate(manager);
        this.bucket = bucket;
    }

    private void ownOpen(UUID attemptId, UUID actor) {
        var a = attempts.findByIdForUpdate(attemptId).filter(v -> v.getUserId().equals(actor))
                .orElseThrow(() -> new NotFoundException("ATTEMPT_NOT_FOUND", "Attempt not found"));
        if (a.getDeadlineAt() == null || a.getStatus() != ExamAttemptStatus.IN_PROGRESS
                || !clock.instant().isBefore(a.getDeadlineAt()))
            throw new ConflictException("ATTEMPT_NOT_OPEN", "This attempt does not accept recordings");
    }

    private record Context(Instant expiresAt, int partNo, String certificate) {
    }

    private Context context(UUID a, UUID q) {
        return jdbc
                .sql("""
                        select r.expires_at,p.order_no,e.certificate_type from questions q join question_sets qs on qs.id=q.question_set_id
                        join section_parts p on p.id=qs.section_part_id join exam_sections s on s.id=p.exam_section_id
                        join exams e on e.id=s.exam_id join exam_attempts a on a.exam_id=e.id
                        join attempt_section_results r on r.exam_attempt_id=a.id and r.section_type=s.section_type
                        where a.id=:a and q.id=:q and q.question_type='SPOKEN_RESPONSE' and r.status='IN_PROGRESS'
                          and (a.mode='FULL' or p.id in(select section_part_id from exam_attempt_parts where exam_attempt_id=a.id))
                        """)
                .param("a", a).param("q", q)
                .query((r, n) -> new Context(r.getTimestamp(1).toInstant(), r.getInt(2), r.getString(3))).optional()
                .orElseThrow(() -> new BadRequestException("QUESTION_NOT_IN_OPEN_SECTION",
                        "The question is not in an open Speaking section"));
    }

    @Override
    public Upload ticket(UUID a, UUID q, long size) {
        UUID actor = users.requireCurrentUserId();
        if (size < 32044 || size > 10485760)
            throw new BadRequestException("RECORDING_SIZE_INVALID", "Recording size is invalid");
        return tx.execute(status -> {
            ownOpen(a, actor);
            var c = context(a, q);
            if (!clock.instant().isBefore(c.expiresAt()))
                throw new ConflictException("SECTION_EXPIRED", "The section has expired");
            long recent = jdbc.sql("select count(*) from exam_answer_uploads where attempt_id=:a and created_at>:since")
                    .param("a", a).param("since", java.sql.Timestamp.from(clock.instant().minus(Duration.ofHours(1))))
                    .query(Long.class).single();
            if (recent >= 30)
                throw new ConflictException("EXAM_UPLOAD_LIMIT", "Too many recording uploads for this attempt");
            int max = "IELTS".equals(c.certificate()) && c.partNo() == 2 ? 120 : 180;
            UUID id = UUID.randomUUID();
            String key = "exam-uploads/" + a + "/" + id + ".wav";
            jdbc.sql(
                    "insert into exam_answer_uploads(id,attempt_id,question_id,user_id,object_key,content_type,content_length,maximum_seconds,created_at) values(:id,:a,:q,:u,:key,'audio/wav',:size,:max,:at)")
                    .param("id", id).param("a", a).param("q", q).param("u", actor).param("key", key).param("size", size)
                    .param("max", max).param("at", java.sql.Timestamp.from(clock.instant())).update();
            Duration ttl = Duration.between(clock.instant(), c.expiresAt()).compareTo(Duration.ofMinutes(5)) < 0
                    ? Duration.between(clock.instant(), c.expiresAt())
                    : Duration.ofMinutes(5);
            return new Upload(id, storage.presignPut(bucket, key, "audio/wav", size, ttl).toString(), "audio/wav", size,
                    max, clock.instant().plus(ttl));
        });
    }

    private record Ticket(UUID questionId, String key, String sealed, long length, int maximum) {
    }

    private Ticket ticket(UUID a, UUID id, UUID user) {
        return jdbc.sql(
                "select question_id,object_key,sealed_object_key,content_length,maximum_seconds from exam_answer_uploads where id=:id and attempt_id=:a and user_id=:u")
                .param("id", id).param("a", a).param("u", user)
                .query((r, n) -> new Ticket(r.getObject(1, UUID.class), r.getString(2), r.getString(3), r.getLong(4),
                        r.getInt(5)))
                .optional().orElseThrow(() -> new NotFoundException("RECORDING_NOT_FOUND", "Recording not found"));
    }

    @Override
    public void seal(UUID a, UUID id) {
        UUID actor = users.requireCurrentUserId();
        Ticket source = ticket(a, id, actor);
        if (source.sealed() != null)
            return;
        String sealed = "exam-sealed/" + a + "/" + UUID.randomUUID() + ".wav";
        boolean retained = false;
        try {
            // External I/O is outside a database transaction; validate the immutable copy, never the writable upload.
            storage.copy(bucket, source.key(), sealed);
            var metadata = storage.metadata(bucket, sealed);
            if (metadata.contentLength() != source.length() || !"audio/wav".equals(metadata.contentType()))
                throw new BadRequestException("RECORDING_INVALID",
                        "Recording metadata does not match the upload ticket");
            PcmWav.validate(storage.download(bucket, sealed), source.maximum());
            retained = Boolean.TRUE.equals(tx.execute(status -> {
                ownOpen(a, actor);
                var c = context(a, source.questionId());
                if (!clock.instant().isBefore(c.expiresAt()))
                    throw new ConflictException("SECTION_EXPIRED", "The section has expired");
                if (ticket(a, id, actor).sealed() != null)
                    return false;
                return jdbc.sql(
                        "update exam_answer_uploads set sealed_object_key=:key,sealed_at=:at where id=:id and sealed_object_key is null")
                        .param("key", sealed).param("at", java.sql.Timestamp.from(clock.instant())).param("id", id)
                        .update() == 1;
            }));
        } finally {
            if (!retained)
                remove(sealed);
        }
        if (retained)
            remove(source.key());
    }

    private void remove(String key) {
        try {
            storage.delete(bucket, key);
        } catch (RuntimeException e) {
            log.warn("Could not remove exam recording {}", key);
        }
    }
}
