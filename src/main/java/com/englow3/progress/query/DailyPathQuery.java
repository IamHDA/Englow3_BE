package com.englow3.progress.query;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.englow3.shared.persistence.SqlTime;
import com.englow3.shared.time.StudyCalendar;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

import lombok.RequiredArgsConstructor;

/**
 * Read model for the daily path: what the learner has done, and what they still owe.
 * <p>
 * This is a declared cross-module reporting read. {@link #studyDays} and {@link #activityTotals} reach into
 * {@code exam_attempts}, which the exam module owns, because a streak that ignores exams would tell a learner who spent
 * two hours on a mock paper that they had not studied. Both are read-only and both are recorded in
 * {@code docs/module-map.md}; nothing here writes outside {@code learning}. {@link #productiveTasks} likewise reads the
 * exam paper tree and the learner's profile and purposes, and the pronunciation and translation reads reach into
 * {@code speaking_prompts}/{@code speaking_attempts} and {@code translation_sets}/{@code translation_items}/
 * {@code translation_attempts}.
 * <p>
 * Pronunciation counts once a recording is {@code ASSESSED}, on the day of {@code assessed_at}; a failed or
 * never-uploaded recording counts for nothing. Translation counts once an attempt is {@code GRADED}, on the day it was
 * submitted ({@code created_at}); a queued attempt is not counted yet, because it may still fail, and a failed one
 * never is. The study days, the experience totals and today's finished work all apply these same rules.
 */
@Component
@RequiredArgsConstructor
public class DailyPathQuery {

    private final JdbcClient jdbcClient;
    private final StudyCalendar calendar;

    /**
     * Every day the learner did anything at all, newest first, across every kind of practice. Counted here rather than
     * per feature so that one screen cannot disagree with another about whether Tuesday counted.
     */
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
                    from quiz_attempts
                   where user_id = :userId and submitted_at >= :from and status = 'SCORED'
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
                  union all
                  select cast(assessed_at at time zone :zone as date)
                    from speaking_attempts
                   where user_id = :userId and status = 'ASSESSED' and assessed_at >= :from
                  union all
                  select cast(created_at at time zone :zone as date)
                    from translation_attempts
                   where user_id = :userId and status = 'GRADED' and created_at >= :from
                ) activity
                 order by day desc
                """).param("zone", calendar.zoneId()).param("userId", userId).param("from", SqlTime.at(from))
                .query(LocalDate.class).list();
    }

    /** Lifetime XP and today's quests in one scan per activity table and one round trip. */
    public ProgressCounters counters(UUID userId, Instant startOfToday, Instant now) {
        return jdbcClient.sql("""
                select f.total as flashcard_reviews,d.total as dictation_sentences,q.total as quiz_attempts,
                  e.total as exam_attempts,a.total as productive_attempts,
                  p.total as pronunciation_prompts,t.total as translation_sentences,
                  f.today as cards_reviewed,r.due as cards_due,q.passed as quizzes_passed,d.today as sentences_typed
                from (select count(*) filter(where reviewed_at>=:epoch) as total,
                        count(*) filter(where reviewed_at>=:today) as today
                      from flashcard_review_logs where user_id=:userId) f
                cross join (select count(*) filter(where attempted_at>=:epoch) as total,
                        count(*) filter(where attempted_at>=:today) as today
                      from dictation_attempts where user_id=:userId) d
                cross join (select count(*) filter(where submitted_at>=:epoch) as total,
                        count(*) filter(where submitted_at>=:today and passed is true) as passed
                      from quiz_attempts where user_id=:userId and status='SCORED') q
                cross join (select count(*) as total from exam_attempts
                      where user_id=:userId and status='SCORED' and mode='FULL' and submitted_at>=:epoch) e
                cross join (select count(*) as total from attempt_section_results r
                          join exam_attempts pa on pa.id=r.exam_attempt_id
                        where pa.user_id=:userId and pa.mode='PRACTICE' and r.status='SUBMITTED'
                          and r.section_type in ('WRITING','SPEAKING') and r.submitted_at>=:epoch) a
                cross join (select count(*) as total from (select distinct speaking_prompt_id,
                          cast(assessed_at at time zone :zone as date)
                        from speaking_attempts
                        where user_id=:userId and status='ASSESSED' and assessed_at>=:epoch) pd) p
                cross join (select count(*) as total from (select distinct translation_item_id,
                          cast(created_at at time zone :zone as date)
                        from translation_attempts
                        where user_id=:userId and status='GRADED' and created_at>=:epoch) sd) t
                cross join (select count(*) as due from flashcard_reviews where user_id=:userId and due_at<=:now) r
                """).param("userId", userId).param("zone", calendar.zoneId()).param("epoch", SqlTime.at(Instant.EPOCH))
                .param("today", SqlTime.at(startOfToday)).param("now", SqlTime.at(now))
                .query((rs, n) -> new ProgressCounters(
                        new ActivityTotals(rs.getLong("flashcard_reviews"), rs.getLong("dictation_sentences"),
                                rs.getLong("quiz_attempts"), rs.getLong("exam_attempts"),
                                rs.getLong("productive_attempts"), rs.getLong("pronunciation_prompts"),
                                rs.getLong("translation_sentences")),
                        new QuestCounts(rs.getLong("cards_reviewed"), rs.getLong("cards_due"),
                                rs.getLong("quizzes_passed"), rs.getLong("sentences_typed"))))
                .single();
    }

    public record ProgressCounters(ActivityTotals totals, QuestCounts quests) {
    }

    /**
     * Units of work done since {@code from}, which is what the experience counter is computed from. One round trip with
     * a subquery per kind rather than a call per kind: the page needs them all and they share nothing to join on.
     * Pronunciation counts distinct prompt-days and translation distinct sentence-days, in the study calendar's zone.
     */
    public ActivityTotals activityTotals(UUID userId, Instant from) {
        return jdbcClient.sql("""
                select
                  (select count(*) from flashcard_review_logs
                    where user_id = :userId and reviewed_at >= :from) as flashcard_reviews,
                  (select count(*) from dictation_attempts
                    where user_id = :userId and attempted_at >= :from) as dictation_sentences,
                  (select count(*) from quiz_attempts
                    where user_id = :userId and submitted_at >= :from and status = 'SCORED') as quiz_attempts,
                  (select count(*) from exam_attempts
                    where user_id = :userId and submitted_at >= :from and status = 'SCORED'
                      and mode = 'FULL') as exam_attempts,
                  (select count(*) from attempt_section_results r
                      join exam_attempts pa on pa.id = r.exam_attempt_id
                    where pa.user_id = :userId and pa.mode = 'PRACTICE' and r.status = 'SUBMITTED'
                      and r.section_type in ('WRITING', 'SPEAKING') and r.submitted_at >= :from) as productive_attempts,
                  (select count(*) from (
                      select distinct speaking_prompt_id, cast(assessed_at at time zone :zone as date)
                        from speaking_attempts
                       where user_id = :userId and status = 'ASSESSED' and assessed_at >= :from
                    ) prompt_days) as pronunciation_prompts,
                  (select count(*) from (
                      select distinct translation_item_id, cast(created_at at time zone :zone as date)
                        from translation_attempts
                       where user_id = :userId and status = 'GRADED' and created_at >= :from
                    ) sentence_days) as translation_sentences
                """).param("userId", userId).param("zone", calendar.zoneId()).param("from", SqlTime.at(from))
                .query((rs, rowNum) -> new ActivityTotals(rs.getLong("flashcard_reviews"),
                        rs.getLong("dictation_sentences"), rs.getLong("quiz_attempts"), rs.getLong("exam_attempts"),
                        rs.getLong("productive_attempts"), rs.getLong("pronunciation_prompts"),
                        rs.getLong("translation_sentences")))
                .single();
    }

    /**
     * The four counts today's quests are measured against, in one round trip rather than four. Each query is a network
     * round trip to the database, and on the daily path those add up to most of the time the page takes.
     * <p>
     * Quizzes count only attempts that reached the quiz's own pass mark - the mark is per quiz, so it is read from the
     * row rather than compared to one global number.
     */
    public QuestCounts questCounts(UUID userId, Instant startOfToday, Instant now) {
        return jdbcClient.sql("""
                select
                  (select count(*) from flashcard_review_logs
                    where user_id = :userId and reviewed_at >= :from) as cards_reviewed,
                  (select count(*) from flashcard_reviews
                    where user_id = :userId and due_at <= :now) as cards_due,
                  (select count(*) from quiz_attempts
                    where user_id = :userId and submitted_at >= :from
                      and status = 'SCORED' and passed is true) as quizzes_passed,
                  (select count(*) from dictation_attempts
                    where user_id = :userId and attempted_at >= :from) as sentences_typed
                """).param("userId", userId).param("from", SqlTime.at(startOfToday)).param("now", SqlTime.at(now))
                .query((rs, rowNum) -> new QuestCounts(rs.getLong("cards_reviewed"), rs.getLong("cards_due"),
                        rs.getLong("quizzes_passed"), rs.getLong("sentences_typed")))
                .single();
    }

    /**
     * Sets with cards the schedule has made due, most owed first. {@code completion_percent} is how much of the set the
     * learner has mastered, so a node can say how far in they are without a second query per row.
     */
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

    /** Sets the learner rated cards in since {@code from}, with how well those answers went. */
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

    /**
     * Published quizzes the learner has not passed, including ones they have never opened. Ordered so a quiz they came
     * close on comes before one they have never seen: finishing something started beats starting something new.
     */
    public List<PendingQuiz> unpassedQuizzes(UUID userId, int limit) {
        return jdbcClient.sql("""
                select q.id, q.title,
                       (select count(*) from quiz_questions where quiz_id = q.id) as question_count,
                       best.score_percentage as best_score
                  from quizzes q
                  left join lateral (
                    select max(a.score_percentage) as score_percentage
                      from quiz_attempts a
                     where a.quiz_id = q.id and a.user_id = :userId and a.status = 'SCORED'
                  ) best on true
                 where q.status = 'PUBLISHED'
                   and coalesce(best.score_percentage, -1) < q.passing_score_percent
                 order by best.score_percentage desc nulls last, q.title
                 limit :limit
                """).param("userId", userId).param("limit", limit).query((rs, rowNum) -> {
            BigDecimal best = rs.getObject("best_score", BigDecimal.class);
            return new PendingQuiz(rs.getObject("id", UUID.class), rs.getString("title"), rs.getLong("question_count"),
                    best == null ? null : best.intValue());
        }).list();
    }

    /** Quizzes submitted since {@code from}, newest first, with the score that submission earned. */
    public List<AttemptedQuiz> quizzesAttemptedSince(UUID userId, Instant from) {
        return jdbcClient.sql("""
                select q.id, q.title, a.score_percentage
                  from quiz_attempts a
                  join quizzes q on q.id = a.quiz_id
                 where a.user_id = :userId and a.submitted_at >= :from and a.status = 'SCORED'
                 order by a.submitted_at desc
                """).param("userId", userId).param("from", SqlTime.at(from)).query((rs, rowNum) -> {
            BigDecimal score = rs.getObject("score_percentage", BigDecimal.class);
            return new AttemptedQuiz(rs.getObject("id", UUID.class), rs.getString("title"),
                    score == null ? null : score.intValue());
        }).list();
    }

    /**
     * Published lessons with sentences the learner has not cleared. The threshold is passed in so this agrees with the
     * service that decides what "cleared" means rather than keeping a second copy of the number.
     */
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

    /** Lessons the learner transcribed in since {@code from}, with how accurate those attempts were. */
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

    /**
     * Prompts with a recording assessed since {@code from}, most recently assessed first, with the best pronunciation
     * score among those recordings - "you did this today, and this is how it went", as for a quiz retaken.
     */
    public List<AssessedPrompt> promptsAssessedSince(UUID userId, Instant from) {
        return jdbcClient.sql("""
                select p.id, p.title, count(*) as attempt_count,
                       cast(round(max(a.pronunciation_percent)) as integer) as best_percent
                  from speaking_attempts a
                  join speaking_prompts p on p.id = a.speaking_prompt_id
                 where a.user_id = :userId and a.status = 'ASSESSED' and a.assessed_at >= :from
                 group by p.id, p.title
                 order by max(a.assessed_at) desc, p.id
                """).param("userId", userId).param("from", SqlTime.at(from))
                .query((rs, rowNum) -> new AssessedPrompt(rs.getObject("id", UUID.class), rs.getString("title"),
                        rs.getLong("attempt_count"), rs.getObject("best_percent", Integer.class)))
                .list();
    }

    /**
     * Sets with sentences submitted since {@code from} and graded, by how many sentences. The score is each sentence's
     * best grade since {@code from}, averaged over those sentences: a set is not graded as a whole, and a retry should
     * not drag down the sentence it improved.
     */
    public List<TranslatedSet> translationSetsSince(UUID userId, Instant from) {
        return jdbcClient.sql("""
                select s.id, s.title, count(*) as sentence_count,
                       cast(round(avg(best.score)) as integer) as score_percent
                  from (
                    select a.translation_set_id, a.translation_item_id, max(a.score) as score
                      from translation_attempts a
                     where a.user_id = :userId and a.status = 'GRADED' and a.created_at >= :from
                     group by a.translation_set_id, a.translation_item_id
                  ) best
                  join translation_sets s on s.id = best.translation_set_id
                 group by s.id, s.title
                 order by sentence_count desc, s.title
                """).param("userId", userId).param("from", SqlTime.at(from))
                .query((rs, rowNum) -> new TranslatedSet(rs.getObject("id", UUID.class), rs.getString("title"),
                        rs.getLong("sentence_count"), rs.getObject("score_percent", Integer.class)))
                .list();
    }

    /**
     * Sentences of each set the learner has no graded attempt at - what finishing the set still pays for. A set with
     * none left, or that does not exist, is absent.
     */
    public Map<UUID, Long> untranslatedSentences(UUID userId, Collection<UUID> setIds) {
        Map<UUID, Long> remaining = new HashMap<>();
        if (setIds.isEmpty()) {
            return remaining;
        }
        jdbcClient.sql("""
                select i.translation_set_id, count(*) as remaining
                  from translation_items i
                 where i.translation_set_id in (:setIds)
                   and not exists (select 1 from translation_attempts a
                                    where a.translation_item_id = i.id and a.user_id = :userId
                                      and a.status = 'GRADED')
                 group by i.translation_set_id
                """).param("userId", userId).param("setIds", setIds).query((rs, rowNum) -> {
            remaining.put(rs.getObject("translation_set_id", UUID.class), rs.getLong("remaining"));
            return null;
        }).list();
        return remaining;
    }

    /**
     * Writing and Speaking parts of published IELTS mock papers for a learner whose goal is IELTS (certificate purpose
     * and an IELTS target, as {@code LearnerGoalReader} reads it); nobody else gets any. A part is practised once a
     * practice attempt of the learner covers it and that attempt's section for the part's skill is handed in. Shows the
     * parts not yet practised and those practised since {@code from}, practised today first, then newest paper.
     */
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
                                 join learning_purposes lpu on lpu.id = ulp.learning_purpose_id
                                where ulp.user_id = :userId and lpu.purpose_code = 'CERTIFICATE')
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

    /** One part of a published IELTS paper to practise: open the exam {@code examId}, practise {@code partId}. */
    public record ProductiveTask(UUID examId, UUID partId, String title, String skill, boolean submittedToday,
            boolean unsubmitted) {
    }

    /**
     * {@code productiveAttempts} is Writing/Speaking work handed in: a SUBMITTED Writing/Speaking section of a PRACTICE
     * attempt (D-EXAM-1). {@code pronunciationPrompts} is distinct (prompt, day) pairs with an assessed recording and
     * {@code translationSentences} distinct (sentence, day) pairs with a graded attempt.
     */
    public record ActivityTotals(long flashcardReviews, long dictationSentences, long quizAttempts, long examAttempts,
            long productiveAttempts, long pronunciationPrompts, long translationSentences) {
        public ActivityTotals(long a, long b, long c, long d) {
            this(a, b, c, d, 0);
        }

        public ActivityTotals(long a, long b, long c, long d, long e) {
            this(a, b, c, d, e, 0, 0);
        }
    }

    public record AssessedPrompt(UUID promptId, String title, long attemptCount, Integer bestPercent) {
    }

    public record TranslatedSet(UUID setId, String title, long sentenceCount, Integer scorePercent) {
    }

    public record QuestCounts(long cardsReviewedToday, long cardsDueNow, long quizzesPassedToday,
            long sentencesTypedToday) {
    }

    public record DueSet(UUID setId, String name, long dueCount, int completionPercent) {
    }

    public record StudiedSet(UUID setId, String name, long cardCount, int recallPercent) {
    }

    public record PendingQuiz(UUID quizId, String title, long questionCount, Integer bestScorePercent) {
    }

    public record AttemptedQuiz(UUID quizId, String title, Integer scorePercent) {
    }

    public record PendingLesson(UUID lessonId, String title, long remainingSentences, int completionPercent) {
    }

    public record PractisedLesson(UUID lessonId, String title, long sentenceCount, int accuracyPercent) {
    }
}
