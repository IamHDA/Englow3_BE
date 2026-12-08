package com.englow3.progress.query;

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
public class DailyPathQuery {

    private final JdbcClient jdbcClient;
    private final StudyCalendar calendar;

    public List<LocalDate> studyDays(UUID userId, Instant from) {
        return jdbcClient.sql("""
                select distinct day from (
                  select cast(reviewed_at at time zone :zone as date) as day
                    from flashcard_review_logs
                   where user_id = :userId and reviewed_at >= :from
                  union all
                  select cast(attempted_at at time zone :zone as date)
                    from dictation_attempts
                   where user_id = :userId and attempted_at >= :from
                  union all
                  select cast(submitted_at at time zone :zone as date)
                    from exam_attempts
                   where user_id = :userId and submitted_at >= :from and status = 'SCORED' and mode = 'FULL'
                  union all
                  select cast(r.submitted_at at time zone :zone as date)
                    from attempt_section_results r
                    join exam_attempts a on a.id = r.exam_attempt_id
                   where a.user_id = :userId and a.mode = 'PRACTICE' and r.status = 'SUBMITTED'
                     and r.section_type in ('WRITING', 'SPEAKING') and r.submitted_at >= :from
                ) activity
                 order by day desc
                """).param("zone", calendar.zoneId()).param("userId", userId).param("from", SqlTime.at(from))
                .query(LocalDate.class).list();
    }

    public ProgressCounters counters(UUID userId, Instant startOfToday, Instant now) {
        return jdbcClient.sql("""
                select f.total as flashcard_reviews,d.total as dictation_sentences,
                  e.total as exam_attempts,a.total as productive_attempts,
                  f.today as cards_reviewed,r.due as cards_due,d.today as sentences_typed
                from (select count(*) filter(where reviewed_at>=:epoch) as total,
                        count(*) filter(where reviewed_at>=:today) as today
                      from flashcard_review_logs where user_id=:userId) f
                cross join (select count(*) filter(where attempted_at>=:epoch) as total,
                        count(*) filter(where attempted_at>=:today) as today
                      from dictation_attempts where user_id=:userId) d
                cross join (select count(*) as total from exam_attempts
                      where user_id=:userId and status='SCORED' and mode='FULL' and submitted_at>=:epoch) e
                cross join (select count(*) as total from attempt_section_results r
                          join exam_attempts pa on pa.id=r.exam_attempt_id
                        where pa.user_id=:userId and pa.mode='PRACTICE' and r.status='SUBMITTED'
                          and r.section_type in ('WRITING','SPEAKING') and r.submitted_at>=:epoch) a
                cross join (select count(*) as due from flashcard_reviews where user_id=:userId and due_at<=:now) r
                """).param("userId", userId).param("epoch", SqlTime.at(Instant.EPOCH))
                .param("today", SqlTime.at(startOfToday)).param("now", SqlTime.at(now))
                .query((rs, n) -> new ProgressCounters(
                        new ActivityTotals(rs.getLong("flashcard_reviews"), rs.getLong("dictation_sentences"),
                                rs.getLong("exam_attempts"), rs.getLong("productive_attempts")),
                        new QuestCounts(rs.getLong("cards_reviewed"), rs.getLong("cards_due"),
                                rs.getLong("sentences_typed"))))
                .single();
    }

    public record ProgressCounters(ActivityTotals totals, QuestCounts quests) {
    }

    public ActivityTotals activityTotals(UUID userId, Instant from) {
        return jdbcClient.sql("""
                select
                  (select count(*) from flashcard_review_logs
                    where user_id = :userId and reviewed_at >= :from) as flashcard_reviews,
                  (select count(*) from dictation_attempts
                    where user_id = :userId and attempted_at >= :from) as dictation_sentences,
                  (select count(*) from exam_attempts
                    where user_id = :userId and submitted_at >= :from and status = 'SCORED'
                      and mode = 'FULL') as exam_attempts,
                  (select count(*) from attempt_section_results r
                      join exam_attempts pa on pa.id = r.exam_attempt_id
                    where pa.user_id = :userId and pa.mode = 'PRACTICE' and r.status = 'SUBMITTED'
                      and r.section_type in ('WRITING', 'SPEAKING') and r.submitted_at >= :from) as productive_attempts
                """).param("userId", userId).param("from", SqlTime.at(from))
                .query((rs, rowNum) -> new ActivityTotals(rs.getLong("flashcard_reviews"),
                        rs.getLong("dictation_sentences"), rs.getLong("exam_attempts"),
                        rs.getLong("productive_attempts")))
                .single();
    }

    public QuestCounts questCounts(UUID userId, Instant startOfToday, Instant now) {
        return jdbcClient.sql("""
                select
                  (select count(*) from flashcard_review_logs
                    where user_id = :userId and reviewed_at >= :from) as cards_reviewed,
                  (select count(*) from flashcard_reviews
                    where user_id = :userId and due_at <= :now) as cards_due,
                  (select count(*) from dictation_attempts
                    where user_id = :userId and attempted_at >= :from) as sentences_typed
                """).param("userId", userId).param("from", SqlTime.at(startOfToday)).param("now", SqlTime.at(now))
                .query((rs, rowNum) -> new QuestCounts(rs.getLong("cards_reviewed"), rs.getLong("cards_due"),
                        rs.getLong("sentences_typed")))
                .single();
    }

    public List<DueSet> dueSets(UUID userId, Instant now, int limit) {
        return jdbcClient.sql("""
                select s.id, s.name,
                       count(*) filter (where r.due_at <= :now) as due_count,
                       cast(round(
                         100.0 * count(*) filter (where r.status = 'MASTERED') / nullif(count(*), 0)
                       ) as integer) as completion_percent
                  from flashcard_reviews r
                  join flashcards c on c.id = r.flashcard_id
                  join flashcard_sets s on s.id = c.flashcard_set_id
                 where r.user_id = :userId and s.status = 'PUBLISHED'
                 group by s.id, s.name
                having count(*) filter (where r.due_at <= :now) > 0
                 order by due_count desc, s.name
                 limit :limit
                """).param("userId", userId).param("now", SqlTime.at(now)).param("limit", limit)
                .query((rs, rowNum) -> new DueSet(rs.getObject("id", UUID.class), rs.getString("name"),
                        rs.getLong("due_count"), rs.getInt("completion_percent")))
                .list();
    }

    public List<StudiedSet> setsStudiedSince(UUID userId, Instant from) {
        return jdbcClient.sql("""
                select s.id, s.name, count(*) as card_count,
                       cast(round(
                         100.0 * count(*) filter (where l.rating <> 'AGAIN') / nullif(count(*), 0)
                       ) as integer) as recall_percent
                  from flashcard_review_logs l
                  join flashcard_sets s on s.id = l.flashcard_set_id
                 where l.user_id = :userId and l.reviewed_at >= :from
                 group by s.id, s.name
                 order by card_count desc
                """).param("userId", userId).param("from", SqlTime.at(from))
                .query((rs, rowNum) -> new StudiedSet(rs.getObject("id", UUID.class), rs.getString("name"),
                        rs.getLong("card_count"), rs.getInt("recall_percent")))
                .list();
    }

    public List<PendingLesson> unfinishedLessons(UUID userId, BigDecimal threshold, int limit) {
        return jdbcClient.sql("""
                select lesson.id, lesson.title, lesson.total - lesson.cleared as remaining,
                       cast(round(100.0 * lesson.cleared / nullif(lesson.total, 0)) as integer) as completion_percent,
                       lesson.attempted
                  from (
                    select l.id, l.title,
                           count(*) as total,
                           count(*) filter (where best.accuracy >= :threshold) as cleared,
                           count(*) filter (where best.accuracy is not null) as attempted
                      from dictation_lessons l
                      join dictation_sentences s on s.dictation_lesson_id = l.id
                      left join lateral (
                        select max(a.accuracy_percent) as accuracy
                          from dictation_attempts a
                         where a.dictation_sentence_id = s.id and a.user_id = :userId
                      ) best on true
                     where l.status = 'PUBLISHED'
                     group by l.id, l.title
                  ) lesson
                 where lesson.total > lesson.cleared
                 order by lesson.attempted desc, lesson.title
                 limit :limit
                """).param("userId", userId).param("threshold", threshold).param("limit", limit)
                .query((rs, rowNum) -> new PendingLesson(rs.getObject("id", UUID.class), rs.getString("title"),
                        rs.getLong("remaining"), rs.getInt("completion_percent")))
                .list();
    }

    public List<PractisedLesson> lessonsPractisedSince(UUID userId, Instant from) {
        return jdbcClient.sql("""
                select l.id, l.title, count(*) as sentence_count,
                       cast(round(avg(a.accuracy_percent)) as integer) as accuracy_percent
                  from dictation_attempts a
                  join dictation_lessons l on l.id = a.dictation_lesson_id
                 where a.user_id = :userId and a.attempted_at >= :from
                 group by l.id, l.title
                 order by sentence_count desc
                """).param("userId", userId).param("from", SqlTime.at(from))
                .query((rs, rowNum) -> new PractisedLesson(rs.getObject("id", UUID.class), rs.getString("title"),
                        rs.getLong("sentence_count"), rs.getInt("accuracy_percent")))
                .list();
    }

    public List<ProductiveTask> productiveTasks(UUID userId, Instant from, int limit) {
        return jdbcClient.sql("""
                select e.id as exam_id, p.id as part_id, e.title || ' - ' || p.title as title, s.section_type,
                       done.today as submitted_today, not done.ever as unsubmitted
                  from section_parts p
                  join exam_sections s on s.id = p.exam_section_id and s.section_type in ('WRITING', 'SPEAKING')
                  join exams e on e.id = s.exam_id and e.status = 'PUBLISHED' and e.exam_type = 'MOCK'
                       and e.certificate_type = 'IELTS'
                  cross join lateral (
                      select count(*) > 0 as ever, coalesce(bool_or(r.submitted_at >= :from), false) as today
                        from exam_attempt_parts ap
                        join exam_attempts a on a.id = ap.exam_attempt_id and a.user_id = :userId
                             and a.mode = 'PRACTICE'
                        join attempt_section_results r on r.exam_attempt_id = a.id and r.section_type = s.section_type
                             and r.status = 'SUBMITTED'
                       where ap.section_part_id = p.id
                  ) done
                 where (not done.ever or done.today)
                   and exists (select 1 from learner_profiles lp
                                where lp.user_id = :userId and lp.target_certificate_type = 'IELTS')
                   and exists (select 1 from user_learning_purposes ulp
                                where ulp.user_id = :userId and ulp.purpose = 'CERTIFICATE')
                   and exists (select 1 from question_sets qs join questions q on q.question_set_id = qs.id
                                where qs.section_part_id = p.id
                                  and q.question_type in ('WRITTEN_RESPONSE', 'SPOKEN_RESPONSE'))
                 order by done.today desc, e.created_at desc, e.id, s.order_no, p.order_no
                 limit :limit
                """).param("userId", userId).param("from", SqlTime.at(from)).param("limit", limit)
                .query((rs, n) -> new ProductiveTask(rs.getObject("exam_id", UUID.class),
                        rs.getObject("part_id", UUID.class), rs.getString("title"), rs.getString("section_type"),
                        rs.getBoolean("submitted_today"), rs.getBoolean("unsubmitted")))
                .list();
    }

    public record ProductiveTask(UUID examId, UUID partId, String title, String skill, boolean submittedToday,
            boolean unsubmitted) {
    }

    public record ActivityTotals(long flashcardReviews, long dictationSentences, long examAttempts,
            long productiveAttempts) {
    }

    public record QuestCounts(long cardsReviewedToday, long cardsDueNow, long sentencesTypedToday) {
    }

    public record DueSet(UUID setId, String name, long dueCount, int completionPercent) {
    }

    public record StudiedSet(UUID setId, String name, long cardCount, int recallPercent) {
    }

    public record PendingLesson(UUID lessonId, String title, long remainingSentences, int completionPercent) {
    }

    public record PractisedLesson(UUID lessonId, String title, long sentenceCount, int accuracyPercent) {
    }
}
