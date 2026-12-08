package com.englow3.dictation.query;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

import com.englow3.shared.persistence.SqlTime;
import com.englow3.shared.time.StudyCalendar;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

import lombok.RequiredArgsConstructor;

@Component
@RequiredArgsConstructor
public class DictationStatsQuery {

    private final JdbcClient jdbcClient;
    private final StudyCalendar calendar;

    public long lessonsCompleted(UUID userId, BigDecimal threshold) {
        Long count = jdbcClient.sql("""
                select count(*) from (
                  select s.dictation_lesson_id,
                         count(*) as total,
                         count(*) filter (where best.accuracy >= :threshold) as cleared
                    from dictation_sentences s
                    left join lateral (
                      select max(a.accuracy_percent) as accuracy
                        from dictation_attempts a
                       where a.dictation_sentence_id = s.id and a.user_id = :userId
                    ) best on true
                   group by s.dictation_lesson_id
                ) lesson
                 where lesson.total > 0 and lesson.total = lesson.cleared
                """).param("userId", userId).param("threshold", threshold).query(Long.class).single();
        return count == null ? 0 : count;
    }

    public int averageAccuracy(UUID userId, Instant from) {
        Integer average = jdbcClient.sql("""
                select cast(round(coalesce(avg(accuracy_percent), 0)) as integer)
                  from dictation_attempts
                 where user_id = :userId and attempted_at >= :from
                """).param("userId", userId).param("from", SqlTime.at(from)).query(Integer.class).optional().orElse(0);
        return average == null ? 0 : average;
    }

    public long listeningSeconds(UUID userId, Instant from) {
        Long seconds = jdbcClient.sql("""
                select coalesce(sum(s.audio_duration_seconds), 0)
                  from dictation_attempts a
                  join dictation_sentences s on s.id = a.dictation_sentence_id
                 where a.user_id = :userId and a.attempted_at >= :from
                """).param("userId", userId).param("from", SqlTime.at(from)).query(Long.class).single();
        return seconds == null ? 0 : seconds;
    }

    public long sentencesPractised(UUID userId, Instant from) {
        return jdbcClient.sql("""
                select count(distinct dictation_sentence_id) from dictation_attempts
                 where user_id = :userId and attempted_at >= :from
                """).param("userId", userId).param("from", SqlTime.at(from)).query(Long.class).single();
    }

    public List<DailyAccuracy> accuracyByDay(UUID userId, Instant from) {
        return jdbcClient.sql("""
                select cast(attempted_at at time zone :zone as date) as day,
                       cast(round(avg(accuracy_percent)) as integer) as accuracy,
                       count(*) as attempts
                  from dictation_attempts
                 where user_id = :userId and attempted_at >= :from
                 group by day
                 order by day
                """).param("zone", calendar.zoneId()).param("userId", userId).param("from", SqlTime.at(from))
                .query((rs, rowNum) -> new DailyAccuracy(rs.getObject("day", LocalDate.class), rs.getInt("accuracy"),
                        rs.getLong("attempts")))
                .list();
    }

    public List<DifficultSentence> difficultSentences(UUID userId, int limit) {
        return jdbcClient.sql("""
                select s.id, s.dictation_lesson_id, s.text, l.topic,
                       cast(round(avg(a.accuracy_percent)) as integer) as accuracy,
                       count(*) as attempts
                  from dictation_attempts a
                  join dictation_sentences s on s.id = a.dictation_sentence_id
                  join dictation_lessons l on l.id = s.dictation_lesson_id
                 where a.user_id = :userId and l.status = 'PUBLISHED'
                 group by s.id, s.dictation_lesson_id, s.text, l.topic
                having count(*) > 1
                 order by avg(a.accuracy_percent) asc
                 limit :limit
                """).param("userId", userId).param("limit", limit)
                .query((rs, rowNum) -> new DifficultSentence(rs.getObject("id", UUID.class),
                        rs.getObject("dictation_lesson_id", UUID.class), rs.getString("text"), rs.getString("topic"),
                        rs.getInt("accuracy"), rs.getLong("attempts")))
                .list();
    }

    public List<SessionSummary> history(UUID userId, int limit) {
        return jdbcClient.sql("""
                select cast(a.attempted_at at time zone :zone as date) as day,
                       l.id as lesson_id,
                       l.title as lesson_title,
                       count(*) as sentences,
                       cast(round(avg(a.accuracy_percent)) as integer) as accuracy,
                       coalesce(sum(s.audio_duration_seconds), 0) as listening_seconds
                  from dictation_attempts a
                  join dictation_sentences s on s.id = a.dictation_sentence_id
                  join dictation_lessons l on l.id = a.dictation_lesson_id
                 where a.user_id = :userId
                 group by day, l.id, l.title
                 order by day desc
                 limit :limit
                """).param("zone", calendar.zoneId()).param("userId", userId).param("limit", limit)
                .query((rs, rowNum) -> new SessionSummary(rs.getObject("day", LocalDate.class),
                        rs.getObject("lesson_id", UUID.class), rs.getString("lesson_title"), rs.getLong("sentences"),
                        rs.getInt("accuracy"), rs.getLong("listening_seconds")))
                .list();
    }

    public List<AttemptText> recentAttemptTexts(UUID userId, Instant from, int limit) {
        return jdbcClient.sql("""
                select s.text as expected, a.response as actual, s.id as sentence_id
                  from dictation_attempts a
                  join dictation_sentences s on s.id = a.dictation_sentence_id
                 where a.user_id = :userId and a.attempted_at >= :from
                 order by a.attempted_at desc
                 limit :limit
                """).param("userId", userId).param("from", SqlTime.at(from)).param("limit", limit)
                .query((rs, rowNum) -> new AttemptText(rs.getObject("sentence_id", UUID.class),
                        rs.getString("expected"), rs.getString("actual")))
                .list();
    }

    public List<LocalDate> practiceDays(UUID userId, Instant from) {
        return jdbcClient.sql("""
                select distinct cast(attempted_at at time zone :zone as date) as day
                  from dictation_attempts
                 where user_id = :userId and attempted_at >= :from
                 order by day desc
                """).param("zone", calendar.zoneId()).param("userId", userId).param("from", SqlTime.at(from))
                .query(LocalDate.class).list();
    }

    public List<MistakeSentence> mistakeQueue(UUID userId, BigDecimal threshold, int limit) {
        return jdbcClient.sql("""
                select s.id, s.audio_object_key, s.audio_duration_seconds, s.audio_start_ms, s.audio_end_ms,
                       l.id as lesson_id, l.title as lesson_title,
                       cast(round(max(a.accuracy_percent)) as integer) as best_accuracy,
                       count(*) as attempts,
                       (array_agg(a.response order by a.attempted_at desc))[1] as last_response
                  from dictation_attempts a
                  join dictation_sentences s on s.id = a.dictation_sentence_id
                  join dictation_lessons l on l.id = s.dictation_lesson_id
                 where a.user_id = :userId and l.status = 'PUBLISHED'
                 group by s.id, s.audio_object_key, s.audio_duration_seconds, s.audio_start_ms, s.audio_end_ms,
                          l.id, l.title
                having max(a.accuracy_percent) < :threshold
                 order by max(a.accuracy_percent) asc, count(*) desc
                 limit :limit
                """).param("userId", userId).param("threshold", threshold).param("limit", limit)
                .query((rs, rowNum) -> new MistakeSentence(rs.getObject("id", UUID.class),
                        rs.getString("audio_object_key"), rs.getInt("audio_duration_seconds"),
                        rs.getObject("audio_start_ms", Integer.class), rs.getObject("audio_end_ms", Integer.class),
                        rs.getObject("lesson_id", UUID.class), rs.getString("lesson_title"), rs.getInt("best_accuracy"),
                        rs.getLong("attempts"), rs.getString("last_response")))
                .list();
    }

    public record MistakeSentence(UUID sentenceId, String audioObjectKey, int audioDurationSeconds,
            Integer audioStartMs, Integer audioEndMs, UUID lessonId, String lessonTitle, int bestAccuracyPercent,
            long attemptCount, String lastResponse) {
    }

    public record DailyAccuracy(LocalDate day, int accuracyPercent, long attemptCount) {
    }

    public record DifficultSentence(UUID sentenceId, UUID lessonId, String text, String topic, int accuracyPercent,
            long attemptCount) {
    }

    public record SessionSummary(LocalDate day, UUID lessonId, String lessonTitle, long sentenceCount,
            int accuracyPercent, long listeningSeconds) {
    }

    public record AttemptText(UUID sentenceId, String expected, String actual) {
    }
}
