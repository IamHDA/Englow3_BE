package com.englow3.progress.query;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;

import com.englow3.progress.helper.ExperiencePoints;
import com.englow3.progress.helper.StudyStreak;
import com.englow3.shared.persistence.SqlTime;
import com.englow3.shared.time.StudyCalendar;
import com.englow3.support.ExamFixture;
import com.englow3.support.LearnerFixture;
import com.englow3.support.PostgresIntegrationTest;

/**
 * The read model behind the daily path, against a real database.
 * <p>
 * This is the query with the most to get wrong: four activity tables unioned for the streak, a cross-module read into
 * {@code exam_attempts}, and several aggregates that divide. None of it is reachable by a unit test - a mocked
 * repository returns whatever it is told, so a join that drops rows looks identical to one that does not.
 */
class DailyPathQueryIntegrationTest extends PostgresIntegrationTest {

    private static final Instant NOW = Instant.parse("2026-03-15T10:00:00Z");
    private static final Instant EPOCH = Instant.EPOCH;

    @Autowired
    private DailyPathQuery query;

    @Autowired
    private JdbcClient jdbc;

    @Autowired
    private StudyCalendar calendar;

    private LearnerFixture fixture;
    private UUID learner;
    private UUID other;

    @BeforeEach
    void setUp() {
        fixture = new LearnerFixture(jdbc);
        learner = fixture.learner();
        other = fixture.learner();
    }

    private static Instant daysAgo(int days) {
        return NOW.minus(days, ChronoUnit.DAYS);
    }

    @Test
    void combinedCountersMatchSeparateQueriesWithHistoryAndOtherLearners() {
        UUID lesson = fixture.publishedDictationLesson("Counter lesson", learner);
        UUID sentence = fixture.dictationSentence(lesson, 1, "The cat sat.");
        fixture.dictationAttempt(learner, lesson, sentence, "x", new BigDecimal("100"), daysAgo(3));
        fixture.dictationAttempt(learner, lesson, sentence, "x", new BigDecimal("100"), NOW);
        fixture.dictationAttempt(other, lesson, sentence, "x", new BigDecimal("100"), NOW);
        var counters = query.counters(learner, daysAgo(1), NOW);
        assertThat(counters.totals()).isEqualTo(query.activityTotals(learner, EPOCH));
        assertThat(counters.quests()).isEqualTo(query.questCounts(learner, daysAgo(1), NOW));
        assertThat(counters.totals().dictationSentences()).isEqualTo(2);
        assertThat(counters.quests().sentencesTypedToday()).isEqualTo(1);
    }

    @Nested
    class StudyDays {

        /** One row per day, however many things were done on it - three sessions on Tuesday is still one day. */
        @Test
        void countsADayOnceHoweverMuchWasDoneOnIt() {
            UUID set = fixture.publishedFlashcardSet("Core", learner);
            UUID card = fixture.flashcard(set, 1, "agenda");
            fixture.reviewLog(learner, card, set, "GOOD", daysAgo(1));
            fixture.reviewLog(learner, card, set, "GOOD", daysAgo(1).plusSeconds(60));

            assertThat(query.studyDays(learner, EPOCH)).hasSize(1);
        }

        /** All four kinds count. A streak that ignored one would tell a learner a day they studied did not happen. */
        @Test
        void countsEveryKindOfPractice() {
            UUID set = fixture.publishedFlashcardSet("Core", learner);
            UUID card = fixture.flashcard(set, 1, "agenda");
            UUID lesson = fixture.publishedDictationLesson("Airport", learner);
            UUID sentence = fixture.dictationSentence(lesson, 1, "The cat sat.");
            UUID quiz = fixture.publishedQuiz("Tenses", learner);

            fixture.reviewLog(learner, card, set, "GOOD", daysAgo(1));
            fixture.dictationAttempt(learner, lesson, sentence, "The cat sat.", new BigDecimal("100.00"), daysAgo(2));
            fixture.quizAttempt(learner, quiz, 80, true, daysAgo(3));
            examAttempt(learner, "SCORED", daysAgo(4));

            assertThat(query.studyDays(learner, EPOCH)).hasSize(4);
        }

        /**
         * The cross-module read, and the reason it is allowed. A learner who spent two hours on a mock paper studied
         * that day; a streak counting only this module's tables would tell them they did not.
         */
        @Test
        void countsADayWhoseOnlyWorkWasAnExam() {
            examAttempt(learner, "SCORED", daysAgo(1));

            assertThat(query.studyDays(learner, EPOCH)).containsExactly(calendar.dayOf(daysAgo(1)));
        }

        /**
         * Half past six in the morning in Hanoi is still the previous evening in UTC. Counted in UTC, an early session
         * landed on yesterday and could break a streak over a night's sleep; it belongs to the learner's day.
         */
        @Test
        void countsAnEarlyMorningSessionOnTheLearnersDay() {
            Instant earlyMorningInHanoi = Instant.parse("2026-03-13T23:30:00Z");
            UUID set = fixture.publishedFlashcardSet("Morning", learner);
            fixture.reviewLog(learner, fixture.flashcard(set, 1, "dawn"), set, "GOOD", earlyMorningInHanoi);

            assertThat(query.studyDays(learner, EPOCH)).containsExactly(LocalDate.of(2026, 3, 14));
        }

        /**
         * An unfinished paper is not a finished one. Counting it would let an opened-and-abandoned tab be a study day.
         */
        @Test
        void doesNotCountAnExamStillInProgress() {
            examAttempt(learner, "IN_PROGRESS", daysAgo(1));

            assertThat(query.studyDays(learner, EPOCH)).isEmpty();
        }

        @Test
        void doesNotCountSomebodyElsesWork() {
            UUID set = fixture.publishedFlashcardSet("Core", other);
            UUID card = fixture.flashcard(set, 1, "agenda");
            fixture.reviewLog(other, card, set, "GOOD", daysAgo(1));

            assertThat(query.studyDays(learner, EPOCH)).isEmpty();
        }

        @Test
        void readsNewestFirst() {
            UUID set = fixture.publishedFlashcardSet("Core", learner);
            UUID card = fixture.flashcard(set, 1, "agenda");
            fixture.reviewLog(learner, card, set, "GOOD", daysAgo(5));
            fixture.reviewLog(learner, card, set, "GOOD", daysAgo(1));

            assertThat(query.studyDays(learner, EPOCH)).isSortedAccordingTo(Comparator.reverseOrder());
        }
    }

    @Nested
    class ActivityTotals {

        /** What the experience counter is derived from. Every unit counted once, from four separate tables. */
        @Test
        void countsEachKindOfWorkSeparately() {
            UUID set = fixture.publishedFlashcardSet("Core", learner);
            UUID card = fixture.flashcard(set, 1, "agenda");
            UUID lesson = fixture.publishedDictationLesson("Airport", learner);
            UUID sentence = fixture.dictationSentence(lesson, 1, "The cat sat.");
            UUID quiz = fixture.publishedQuiz("Tenses", learner);

            fixture.reviewLog(learner, card, set, "GOOD", daysAgo(1));
            fixture.reviewLog(learner, card, set, "AGAIN", daysAgo(1));
            fixture.dictationAttempt(learner, lesson, sentence, "x", new BigDecimal("50.00"), daysAgo(1));
            fixture.quizAttempt(learner, quiz, 80, true, daysAgo(1));
            examAttempt(learner, "SCORED", daysAgo(1));

            var totals = query.activityTotals(learner, EPOCH);

            assertThat(totals.flashcardReviews()).isEqualTo(2);
            assertThat(totals.dictationSentences()).isEqualTo(1);
            assertThat(totals.quizAttempts()).isEqualTo(1);
            assertThat(totals.examAttempts()).isEqualTo(1);
        }

        /** A learner who has done nothing gets zeros, not an empty result the caller has to handle. */
        @Test
        void answersZeroForALearnerWhoHasDoneNothing() {
            var totals = query.activityTotals(learner, EPOCH);

            assertThat(totals.flashcardReviews()).isZero();
            assertThat(totals.examAttempts()).isZero();
        }
    }

    @Nested
    class DueCards {

        @Test
        void countsOnlyCardsThatHaveComeDue() {
            UUID set = fixture.publishedFlashcardSet("Core", learner);
            fixture.review(learner, fixture.flashcard(set, 1, "agenda"), "LEARNING", daysAgo(1));
            fixture.review(learner, fixture.flashcard(set, 2, "brief"), "LEARNING", NOW.plusSeconds(3_600));

            assertThat(query.questCounts(learner, EPOCH, NOW).cardsDueNow()).isEqualTo(1);
        }

        /** A set with nothing due does not appear at all - the roadmap lists work, not everything owned. */
        @Test
        void leavesOutASetWithNothingDue() {
            UUID set = fixture.publishedFlashcardSet("Core", learner);
            fixture.review(learner, fixture.flashcard(set, 1, "agenda"), "LEARNING", NOW.plusSeconds(3_600));

            assertThat(query.dueSets(learner, NOW, 3)).isEmpty();
        }

        /**
         * A card from an unpublished set is not practisable, so it must not appear as work. Without the status filter
         * an admin's draft would show up on their own roadmap.
         */
        @Test
        void leavesOutASetThatIsNotPublished() {
            UUID set = fixture.draftFlashcardSet("Draft", learner);
            fixture.review(learner, fixture.flashcard(set, 1, "agenda"), "LEARNING", daysAgo(1));

            assertThat(query.dueSets(learner, NOW, 3)).isEmpty();
        }

        @Test
        void reportsHowFarThroughTheSetTheLearnerIs() {
            UUID set = fixture.publishedFlashcardSet("Core", learner);
            fixture.review(learner, fixture.flashcard(set, 1, "agenda"), "MASTERED", daysAgo(1));
            fixture.review(learner, fixture.flashcard(set, 2, "brief"), "LEARNING", daysAgo(1));
            fixture.review(learner, fixture.flashcard(set, 3, "concur"), "LEARNING", daysAgo(1));
            fixture.review(learner, fixture.flashcard(set, 4, "draft"), "LEARNING", daysAgo(1));

            var due = query.dueSets(learner, NOW, 3);

            assertThat(due).singleElement().satisfies(set1 -> {
                assertThat(set1.dueCount()).isEqualTo(4);
                assertThat(set1.completionPercent()).isEqualTo(25);
            });
        }

        @Test
        void putsTheSetWithTheMostOwedFirst() {
            UUID small = fixture.publishedFlashcardSet("Small", learner);
            UUID big = fixture.publishedFlashcardSet("Big", learner);
            fixture.review(learner, fixture.flashcard(small, 1, "agenda"), "LEARNING", daysAgo(1));
            fixture.review(learner, fixture.flashcard(big, 1, "brief"), "LEARNING", daysAgo(1));
            fixture.review(learner, fixture.flashcard(big, 2, "concur"), "LEARNING", daysAgo(1));

            assertThat(query.dueSets(learner, NOW, 3)).extracting(DailyPathQuery.DueSet::name).containsExactly("Big",
                    "Small");
        }
    }

    @Nested
    class Quizzes {

        /** The pass mark is per quiz, so passing is read from the attempt rather than compared to one global number. */
        @Test
        void countsOnlyAttemptsThatPassed() {
            UUID quiz = fixture.publishedQuiz("Tenses", learner);
            fixture.quizAttempt(learner, quiz, 80, true, daysAgo(1));
            fixture.quizAttempt(learner, quiz, 40, false, daysAgo(1));

            assertThat(query.questCounts(learner, EPOCH, NOW).quizzesPassedToday()).isEqualTo(1);
        }

        /** A quiz already passed is not outstanding work, whatever else the learner did on it. */
        @Test
        void leavesOutAQuizTheLearnerHasPassed() {
            UUID passed = fixture.publishedQuiz("Passed", learner);
            UUID failed = fixture.publishedQuiz("Failed", learner);
            fixture.quizAttempt(learner, passed, 80, true, daysAgo(1));
            fixture.quizAttempt(learner, failed, 40, false, daysAgo(1));

            assertThat(query.unpassedQuizzes(learner, 50)).extracting(DailyPathQuery.PendingQuiz::quizId)
                    .contains(failed).doesNotContain(passed);
        }

        /** Never attempted is also unpassed, and the best score is null rather than zero - nothing was measured. */
        @Test
        void showsNoScoreForAQuizNobodyHasTried() {
            UUID untried = fixture.publishedQuiz("Untried", learner);

            // A generous limit, because quizzes are content and every test in this class shares the database. The
            // assertion is about this quiz, not about where it lands in a list the rest of the suite also writes to.
            assertThat(query.unpassedQuizzes(learner, 100)).filteredOn(quiz -> quiz.quizId().equals(untried))
                    .singleElement().satisfies(quiz -> assertThat(quiz.bestScorePercent()).isNull());
        }

        /** The limit is what keeps the roadmap a plan rather than a backlog, so it has to actually bite. */
        @Test
        void handsBackNoMoreThanAsked() {
            for (int i = 0; i < 5; i++) {
                fixture.publishedQuiz("Limit " + i, learner);
            }

            assertThat(query.unpassedQuizzes(learner, 3)).hasSize(3);
        }
    }

    @Nested
    class Dictation {

        /** A lesson is unfinished while any sentence is below the threshold. */
        @Test
        void countsTheSentencesStillShortOfTheThreshold() {
            UUID lesson = fixture.publishedDictationLesson("Airport", learner);
            UUID cleared = fixture.dictationSentence(lesson, 1, "One.");
            UUID missed = fixture.dictationSentence(lesson, 2, "Two.");
            fixture.dictationSentence(lesson, 3, "Three.");
            fixture.dictationAttempt(learner, lesson, cleared, "One.", new BigDecimal("100.00"), daysAgo(1));
            fixture.dictationAttempt(learner, lesson, missed, "wrong", new BigDecimal("20.00"), daysAgo(1));

            assertThat(query.unfinishedLessons(learner, new BigDecimal("80"), 50))
                    .filteredOn(pending -> pending.lessonId().equals(lesson)).singleElement()
                    .satisfies(pending -> assertThat(pending.remainingSentences()).isEqualTo(2));
        }

        /** Best attempt counts, not latest: a learner who got it right once has done that line. */
        @Test
        void readsTheBestAttemptNotTheLast() {
            UUID lesson = fixture.publishedDictationLesson("Airport", learner);
            UUID sentence = fixture.dictationSentence(lesson, 1, "One.");
            fixture.dictationAttempt(learner, lesson, sentence, "One.", new BigDecimal("100.00"), daysAgo(2));
            fixture.dictationAttempt(learner, lesson, sentence, "wrong", new BigDecimal("10.00"), daysAgo(1));

            assertThat(query.unfinishedLessons(learner, new BigDecimal("80"), 50))
                    .noneMatch(pending -> pending.lessonId().equals(lesson));
        }
    }

    /**
     * Writing and Speaking suggestions come from the parts of published IELTS mock papers, for IELTS learners only. The
     * database is shared with other tests, so every assertion looks at this test's own papers.
     */
    @Nested
    class ProductiveTasks {

        private static final Instant TODAY = Instant.parse("2026-03-15T00:00:00Z");
        private static final Instant LATE = Instant.parse("2100-01-01T00:00:00Z");

        private ExamFixture exams;

        @BeforeEach
        void setUpPapers() {
            exams = new ExamFixture(jdbc);
            ieltsLearner(learner);
        }

        @Test
        void suggestsTheWritingAndSpeakingPartsOfAPublishedIeltsPaper() {
            Paper paper = paper("IELTS Mock A", "PUBLISHED", "IELTS", "MOCK", LATE);

            var tasks = mine(query.productiveTasks(learner, TODAY, 1_000), paper);

            assertThat(tasks).extracting(DailyPathQuery.ProductiveTask::partId).containsExactly(paper.task1(),
                    paper.task2(), paper.speaking());
            assertThat(tasks).extracting(DailyPathQuery.ProductiveTask::skill).containsExactly("WRITING", "WRITING",
                    "SPEAKING");
            assertThat(tasks).allSatisfy(task -> {
                assertThat(task.examId()).isEqualTo(paper.exam());
                assertThat(task.unsubmitted()).isTrue();
                assertThat(task.submittedToday()).isFalse();
            });
            assertThat(tasks.get(0).title()).isEqualTo("IELTS Mock A - Task 1");
        }

        /** Practised today shows as done and leads; practised earlier is not suggested again. */
        @Test
        void flagsWhatWasPractisedTodayAndDropsWhatWasPractisedBefore() {
            Paper paper = paper("IELTS Mock B", "PUBLISHED", "IELTS", "MOCK", LATE);
            practice(learner, paper.exam(), Set.of(paper.speaking()), "SPEAKING", "SUBMITTED", NOW.minusSeconds(60));
            practice(learner, paper.exam(), Set.of(paper.task2()), "WRITING", "SUBMITTED", daysAgo(1));

            var tasks = mine(query.productiveTasks(learner, TODAY, 1_000), paper);

            assertThat(tasks).extracting(DailyPathQuery.ProductiveTask::partId).containsExactly(paper.speaking(),
                    paper.task1());
            assertThat(tasks.get(0).submittedToday()).isTrue();
            assertThat(tasks.get(0).unsubmitted()).isFalse();
            assertThat(tasks.get(1).submittedToday()).isFalse();
            assertThat(tasks.get(1).unsubmitted()).isTrue();
        }

        /**
         * A part counts as practised only once the section of its skill is handed in, not when it was merely chosen.
         */
        @Test
        void countsOnlyHandedInSectionsOfThePracticeAttempt() {
            Paper paper = paper("IELTS Mock C", "PUBLISHED", "IELTS", "MOCK", LATE);
            UUID attempt = practice(learner, paper.exam(), Set.of(paper.task1(), paper.speaking()), "SPEAKING",
                    "SUBMITTED", NOW.minusSeconds(60));
            section(attempt, "WRITING", "NOT_STARTED", null);

            var tasks = mine(query.productiveTasks(learner, TODAY, 1_000), paper);

            assertThat(tasks).extracting(DailyPathQuery.ProductiveTask::partId).containsExactly(paper.speaking(),
                    paper.task1(), paper.task2());
            assertThat(tasks).extracting(DailyPathQuery.ProductiveTask::unsubmitted).containsExactly(false, true, true);
        }

        @Test
        void ignoresSomebodyElsesPractice() {
            Paper paper = paper("IELTS Mock D", "PUBLISHED", "IELTS", "MOCK", LATE);
            practice(other, paper.exam(), Set.of(paper.task1()), "WRITING", "SUBMITTED", NOW.minusSeconds(60));

            assertThat(mine(query.productiveTasks(learner, TODAY, 1_000), paper)).hasSize(3)
                    .allMatch(DailyPathQuery.ProductiveTask::unsubmitted);
        }

        @Test
        void suggestsNothingToALearnerWithoutAnIeltsGoal() {
            Paper paper = paper("IELTS Mock E", "PUBLISHED", "IELTS", "MOCK", LATE);
            UUID toeic = fixture.learner();
            certificatePurpose(toeic);
            profile(toeic, "TOEIC");
            UUID noPurpose = fixture.learner();
            profile(noPurpose, "IELTS");
            UUID levelGoal = fixture.learner();
            profile(levelGoal, null);
            UUID noProfile = fixture.learner();

            for (UUID user : List.of(toeic, noPurpose, levelGoal, noProfile)) {
                assertThat(mine(query.productiveTasks(user, TODAY, 1_000), paper)).isEmpty();
            }
        }

        @Test
        void leavesOutPapersThatAreNotPublishedIeltsMocks() {
            Paper draft = paper("IELTS draft", "DRAFT", "IELTS", "MOCK", LATE);
            Paper toeic = paper("TOEIC paper", "PUBLISHED", "TOEIC", "MOCK", LATE);
            Paper levelCheck = paper("Level check", "PUBLISHED", "IELTS", "LEVEL_CHECK", LATE);
            Paper archived = paper("IELTS archived", "ARCHIVED", "IELTS", "MOCK", LATE);

            var tasks = query.productiveTasks(learner, TODAY, 1_000);

            for (Paper excluded : List.of(draft, toeic, levelCheck, archived)) {
                assertThat(mine(tasks, excluded)).isEmpty();
            }
        }

        /** Practised today first, then the newest paper; the limit cuts the rest. */
        @Test
        void ordersPractisedTodayThenNewestPaperAndLimits() {
            Paper older = paper("IELTS older", "PUBLISHED", "IELTS", "MOCK", LATE);
            Paper newer = paper("IELTS newer", "PUBLISHED", "IELTS", "MOCK", LATE.plusSeconds(60));
            practice(learner, older.exam(), Set.of(older.speaking()), "SPEAKING", "SUBMITTED", NOW.minusSeconds(60));

            var all = query.productiveTasks(learner, TODAY, 1_000);

            assertThat(all.get(0).partId()).isEqualTo(older.speaking());
            assertThat(all.stream().filter(task -> Set.of(older.exam(), newer.exam()).contains(task.examId()))
                    .map(DailyPathQuery.ProductiveTask::partId)).containsExactly(older.speaking(), newer.task1(),
                            newer.task2(), newer.speaking(), older.task1(), older.task2());
            assertThat(query.productiveTasks(learner, TODAY, 3)).isEqualTo(all.subList(0, 3));
        }

        private List<DailyPathQuery.ProductiveTask> mine(List<DailyPathQuery.ProductiveTask> tasks, Paper paper) {
            return tasks.stream().filter(task -> task.examId().equals(paper.exam())).toList();
        }

        /** Writing Task 1 and 2, one Speaking part, and a Listening part, which is never suggested. */
        private Paper paper(String title, String status, String certificate, String type, Instant createdAt) {
            UUID exam = exams.publishedExam(title, learner);
            jdbc.sql("""
                    update exams set status = :status, certificate_type = :certificate, exam_type = :type,
                                     created_at = :createdAt
                     where id = :id
                    """).param("status", status).param("certificate", certificate).param("type", type)
                    .param("createdAt", SqlTime.at(createdAt)).param("id", exam).update();
            UUID listening = exams.section(exam, 1, "LISTENING");
            UUID writing = exams.section(exam, 2, "WRITING");
            UUID speaking = exams.section(exam, 3, "SPEAKING");
            UUID listeningPart = exams.part(listening, 1, "Part 1");
            exams.question(exams.questionSet(listeningPart, 1), 1, "Where?");
            UUID task1 = exams.part(writing, 1, "Task 1");
            UUID task2 = exams.part(writing, 2, "Task 2");
            UUID speakingPart = exams.part(speaking, 1, "Speaking Part 1");
            productiveQuestion(task1, "WRITTEN_RESPONSE", "WRITING", "TASK_1");
            productiveQuestion(task2, "WRITTEN_RESPONSE", "WRITING", "TASK_2");
            productiveQuestion(speakingPart, "SPOKEN_RESPONSE", "SPEAKING", "PART_1");
            return new Paper(exam, task1, task2, speakingPart);
        }

        private void productiveQuestion(UUID part, String type, String skill, String taskType) {
            jdbc.sql("""
                    insert into questions (id, question_set_id, question_type, content, difficulty_level, skill_type,
                                           order_no, max_raw_score, task_type)
                    values (:id, :setId, :type, 'Prompt', 'MEDIUM', :skill, 1, 9, :taskType)
                    """).param("id", UUID.randomUUID()).param("setId", exams.questionSet(part, 1)).param("type", type)
                    .param("skill", skill).param("taskType", taskType).update();
        }

        private UUID ieltsLearner(UUID user) {
            certificatePurpose(user);
            profile(user, "IELTS");
            return user;
        }

        private void certificatePurpose(UUID user) {
            jdbc.sql("""
                    insert into user_learning_purposes (user_id, learning_purpose_id)
                    select :id, id from learning_purposes where purpose_code = 'CERTIFICATE'
                    """).param("id", user).update();
        }

        private void profile(UUID user, String certificate) {
            jdbc.sql("insert into learner_profiles (id, user_id, target_certificate_type) values (:id, :user, :cert)")
                    .param("id", UUID.randomUUID()).param("user", user).param("cert", certificate).update();
        }
    }

    /**
     * D-EXAM-1: a Writing or Speaking section handed in on a PRACTICE attempt earns XP and marks the day, dated at the
     * section's {@code submitted_at}. Opened-but-unsubmitted sections, Listening/Reading practice and full attempts do
     * not.
     */
    @Nested
    class PracticeHandIns {

        private UUID exam;
        private UUID part;

        @BeforeEach
        void setUpPaper() {
            ExamFixture exams = new ExamFixture(jdbc);
            exam = exams.publishedExam("Hand-in paper", learner);
            part = exams.part(exams.section(exam, 1, "WRITING"), 1, "Task 1");
        }

        @Test
        void aHandedInWritingOrSpeakingSectionEarnsXpAndMarksTheDay() {
            practice(learner, exam, Set.of(part), "WRITING", "SUBMITTED", daysAgo(2));
            practice(learner, exam, Set.of(part), "SPEAKING", "SUBMITTED", daysAgo(1));

            assertThat(query.studyDays(learner, EPOCH)).containsExactly(calendar.dayOf(daysAgo(1)),
                    calendar.dayOf(daysAgo(2)));
            assertThat(query.activityTotals(learner, EPOCH).productiveAttempts()).isEqualTo(2);
            assertThat(query.counters(learner, daysAgo(1), NOW).totals().productiveAttempts()).isEqualTo(2);
        }

        /** The day is the hand-in's, not the day the practice was started. */
        @Test
        void isDatedAtTheSectionsSubmittedAt() {
            UUID attempt = practice(learner, exam, Set.of(part), "WRITING", "SUBMITTED", daysAgo(5));
            jdbc.sql("update attempt_section_results set submitted_at = :at where exam_attempt_id = :id")
                    .param("at", SqlTime.at(daysAgo(1))).param("id", attempt).update();

            assertThat(query.studyDays(learner, EPOCH)).containsExactly(calendar.dayOf(daysAgo(1)));
            assertThat(query.activityTotals(learner, daysAgo(2)).productiveAttempts()).isEqualTo(1);
            assertThat(query.activityTotals(learner, NOW).productiveAttempts()).isZero();
        }

        @Test
        void anOpenedButUnsubmittedSectionEarnsNothing() {
            practice(learner, exam, Set.of(part), "WRITING", "NOT_STARTED", null);
            practice(learner, exam, Set.of(part), "SPEAKING", "IN_PROGRESS", null);

            assertThat(query.studyDays(learner, EPOCH)).isEmpty();
            assertThat(query.activityTotals(learner, EPOCH).productiveAttempts()).isZero();
        }

        @Test
        void listeningAndReadingPracticeStillEarnNothing() {
            practice(learner, exam, Set.of(part), "LISTENING", "SUBMITTED", daysAgo(1));
            practice(learner, exam, Set.of(part), "READING", "SUBMITTED", daysAgo(2));

            assertThat(query.studyDays(learner, EPOCH)).isEmpty();
            assertThat(query.activityTotals(learner, EPOCH).productiveAttempts()).isZero();
        }

        /** A full attempt's Writing section is part of the paper, which counts once, when it is scored. */
        @Test
        void aFullAttemptsWritingSectionEarnsNothingOfItsOwn() {
            UUID attempt = practice(learner, exam, Set.of(part), "WRITING", "SUBMITTED", daysAgo(1));
            jdbc.sql("delete from exam_attempt_parts where exam_attempt_id = :id").param("id", attempt).update();
            jdbc.sql("update exam_attempts set mode = 'FULL' where id = :id").param("id", attempt).update();

            assertThat(query.studyDays(learner, EPOCH)).isEmpty();
            assertThat(query.activityTotals(learner, EPOCH).productiveAttempts()).isZero();
        }

        @Test
        void doesNotCountSomebodyElsesHandIn() {
            practice(other, exam, Set.of(part), "WRITING", "SUBMITTED", daysAgo(1));

            assertThat(query.studyDays(learner, EPOCH)).isEmpty();
            assertThat(query.activityTotals(learner, EPOCH).productiveAttempts()).isZero();
        }
    }

    /**
     * Pronunciation counts once a recording is ASSESSED, on the day it was assessed; translation once an attempt is
     * GRADED, on the day it was submitted. Pronunciation pays per prompt-day and translation per sentence-day.
     */
    @Nested
    class PronunciationAndTranslation {

        private UUID prompt;
        private UUID otherPrompt;
        private UUID set;
        private UUID sentence1;
        private UUID sentence2;
        private UUID sentence3;

        @BeforeEach
        void setUpContent() {
            prompt = fixture.speakingPrompt("Ship or sheep", other, "PUBLISHED", "A2");
            otherPrompt = fixture.speakingPrompt("Think or sink", other, "PUBLISHED", "A2");
            set = fixture.translationSet("At the market", other, "PUBLISHED", "A2");
            sentence1 = fixture.translationItem(set, 1);
            sentence2 = fixture.translationItem(set, 2);
            sentence3 = fixture.translationItem(set, 3);
        }

        /** Flashcards on day 3 and day 1, only a recording on day 2: the streak runs through all three. */
        @Test
        void aDayWithOnlyAnAssessedRecordingKeepsTheStreak() {
            UUID cards = fixture.publishedFlashcardSet("Core", learner);
            UUID card = fixture.flashcard(cards, 1, "agenda");
            fixture.reviewLog(learner, card, cards, "GOOD", daysAgo(3));
            fixture.speakingAttempt(learner, prompt, "ASSESSED", new BigDecimal("71.50"), daysAgo(2));
            fixture.reviewLog(learner, card, cards, "GOOD", daysAgo(1));

            List<LocalDate> days = query.studyDays(learner, EPOCH);

            assertThat(days).containsExactly(calendar.dayOf(daysAgo(1)), calendar.dayOf(daysAgo(2)),
                    calendar.dayOf(daysAgo(3)));
            assertThat(StudyStreak.count(days, calendar.dayOf(NOW))).isEqualTo(3);
        }

        @Test
        void aDayWithOnlyAGradedTranslationKeepsTheStreak() {
            UUID cards = fixture.publishedFlashcardSet("Core", learner);
            UUID card = fixture.flashcard(cards, 1, "agenda");
            fixture.reviewLog(learner, card, cards, "GOOD", daysAgo(2));
            fixture.translationAttempt(learner, set, sentence1, "GRADED", 80, daysAgo(1));

            List<LocalDate> days = query.studyDays(learner, EPOCH);

            assertThat(days).containsExactly(calendar.dayOf(daysAgo(1)), calendar.dayOf(daysAgo(2)));
            assertThat(StudyStreak.count(days, calendar.dayOf(NOW))).isEqualTo(2);
        }

        /**
         * A recording that failed assessment, or was never uploaded or assessed, is not a study day and pays nothing.
         */
        @Test
        void aRecordingThatWasNotAssessedCountsForNothing() {
            UUID cards = fixture.publishedFlashcardSet("Core", learner);
            UUID card = fixture.flashcard(cards, 1, "agenda");
            fixture.reviewLog(learner, card, cards, "GOOD", daysAgo(3));
            fixture.speakingAttempt(learner, prompt, "FAILED", null, daysAgo(2));
            fixture.speakingAttempt(learner, prompt, "QUEUED", null, daysAgo(2));
            fixture.speakingAttempt(learner, otherPrompt, "AWAITING_UPLOAD", null, daysAgo(2));
            fixture.reviewLog(learner, card, cards, "GOOD", daysAgo(1));

            List<LocalDate> days = query.studyDays(learner, EPOCH);

            assertThat(days).containsExactly(calendar.dayOf(daysAgo(1)), calendar.dayOf(daysAgo(3)));
            assertThat(StudyStreak.count(days, calendar.dayOf(NOW))).as("day 2 is a gap").isEqualTo(1);
            assertThat(query.activityTotals(learner, EPOCH).pronunciationPrompts()).isZero();
            assertThat(query.promptsAssessedSince(learner, EPOCH)).isEmpty();
        }

        /** A translation still waiting for its grade, or whose grading failed, is not a study day and pays nothing. */
        @Test
        void aTranslationThatWasNotGradedCountsForNothing() {
            fixture.translationAttempt(learner, set, sentence1, "QUEUED", null, daysAgo(1));
            fixture.translationAttempt(learner, set, sentence2, "FAILED", null, daysAgo(1));

            assertThat(query.studyDays(learner, EPOCH)).isEmpty();
            assertThat(query.activityTotals(learner, EPOCH).translationSentences()).isZero();
            assertThat(query.translationSetsSince(learner, EPOCH)).isEmpty();
        }

        /** The day of a translation is the day it was handed in, not the day its grade came back. */
        @Test
        void aTranslationIsDatedAtItsSubmission() {
            Instant lateEvening = Instant.parse("2026-03-13T16:59:00Z"); // 23:59 in Hanoi
            fixture.translationAttempt(learner, set, sentence1, "GRADED", 80, lateEvening);
            jdbc.sql("update translation_attempts set graded_at = :at where user_id = :id")
                    .param("at", SqlTime.at(lateEvening.plusSeconds(120))).param("id", learner).update();

            assertThat(query.studyDays(learner, EPOCH)).containsExactly(LocalDate.of(2026, 3, 13));
        }

        /**
         * Thirty takes of one sentence pay once that day: pronunciation counts distinct prompt-days and translation
         * distinct sentence-days, in the learner's zone, and the combined counters agree with the separate query.
         */
        @Test
        void paysPronunciationOncePerPromptPerDayAndTranslationOncePerSentencePerDay() {
            // Prompt 1: three takes today, and two takes on one Hanoi day straddling UTC midnight, plus one failure.
            fixture.speakingAttempt(learner, prompt, "ASSESSED", new BigDecimal("50"), NOW.minusSeconds(3_000));
            fixture.speakingAttempt(learner, prompt, "ASSESSED", new BigDecimal("60"), NOW.minusSeconds(2_000));
            fixture.speakingAttempt(learner, prompt, "ASSESSED", new BigDecimal("70"), NOW.minusSeconds(1_000));
            fixture.speakingAttempt(learner, prompt, "ASSESSED", new BigDecimal("40"),
                    Instant.parse("2026-03-13T23:30:00Z"));
            fixture.speakingAttempt(learner, prompt, "ASSESSED", new BigDecimal("45"),
                    Instant.parse("2026-03-14T01:00:00Z"));
            fixture.speakingAttempt(learner, prompt, "FAILED", null, daysAgo(4));
            // Prompt 2: once today. Somebody else's take of prompt 2 is not ours.
            fixture.speakingAttempt(learner, otherPrompt, "ASSESSED", new BigDecimal("90"), NOW.minusSeconds(500));
            fixture.speakingAttempt(other, otherPrompt, "ASSESSED", new BigDecimal("90"), NOW.minusSeconds(500));
            // Sentence 1 twice today and once two days ago, sentence 2 once today; sentence 3 only queued/failed.
            fixture.translationAttempt(learner, set, sentence1, "GRADED", 60, NOW.minusSeconds(3_000));
            fixture.translationAttempt(learner, set, sentence1, "GRADED", 85, NOW.minusSeconds(2_000));
            fixture.translationAttempt(learner, set, sentence1, "GRADED", 70, daysAgo(2));
            fixture.translationAttempt(learner, set, sentence2, "GRADED", 75, NOW.minusSeconds(1_000));
            fixture.translationAttempt(learner, set, sentence3, "QUEUED", null, NOW.minusSeconds(500));
            fixture.translationAttempt(learner, set, sentence3, "FAILED", null, NOW.minusSeconds(400));
            fixture.translationAttempt(other, set, sentence3, "GRADED", 90, NOW.minusSeconds(400));

            var totals = query.activityTotals(learner, EPOCH);

            assertThat(totals.pronunciationPrompts()).as("prompt 1 today and on the 14th, prompt 2 today").isEqualTo(3);
            assertThat(totals.translationSentences()).as("sentence 1 today and two days ago, sentence 2 today")
                    .isEqualTo(3);
            assertThat(query.counters(learner, calendar.startOfToday(), NOW).totals()).isEqualTo(totals);
            assertThat(ExperiencePoints.totalXp(new ExperiencePoints.Activity(0, 0, 0, 0, 0,
                    totals.pronunciationPrompts(), totals.translationSentences())))
                            .isEqualTo(3L * ExperiencePoints.PRONUNCIATION_PROMPT_XP
                                    + 3L * ExperiencePoints.TRANSLATION_SENTENCE_XP);
            assertThat(query.activityTotals(other, EPOCH).pronunciationPrompts()).isEqualTo(1);
        }

        /** Today's finished work: one node per prompt with today's best, one per set with its sentences' best. */
        @Test
        void listsTodaysPromptsAndSetsWithTheBestOfToday() {
            Instant startOfToday = NOW.minusSeconds(4_000);
            fixture.speakingAttempt(learner, prompt, "ASSESSED", new BigDecimal("55.40"), NOW.minusSeconds(3_000));
            fixture.speakingAttempt(learner, prompt, "ASSESSED", new BigDecimal("71.60"), NOW.minusSeconds(2_000));
            fixture.speakingAttempt(learner, prompt, "ASSESSED", new BigDecimal("80"), daysAgo(1));
            fixture.speakingAttempt(learner, otherPrompt, "FAILED", null, NOW.minusSeconds(1_000));
            fixture.translationAttempt(learner, set, sentence1, "GRADED", 60, NOW.minusSeconds(3_000));
            fixture.translationAttempt(learner, set, sentence1, "GRADED", 90, NOW.minusSeconds(2_000));
            fixture.translationAttempt(learner, set, sentence2, "GRADED", 71, NOW.minusSeconds(1_000));
            fixture.translationAttempt(learner, set, sentence3, "GRADED", 100, daysAgo(1));

            assertThat(query.promptsAssessedSince(learner, startOfToday)).singleElement().satisfies(found -> {
                assertThat(found.promptId()).isEqualTo(prompt);
                assertThat(found.title()).isEqualTo("Ship or sheep");
                assertThat(found.attemptCount()).isEqualTo(2);
                assertThat(found.bestPercent()).isEqualTo(72);
            });
            assertThat(query.translationSetsSince(learner, startOfToday)).singleElement().satisfies(found -> {
                assertThat(found.setId()).isEqualTo(set);
                assertThat(found.sentenceCount()).isEqualTo(2);
                assertThat(found.scorePercent()).as("(90 + 71) / 2, rounded").isEqualTo(81);
            });
        }

        /** What a scheduled set still pays for: its sentences with no graded attempt by this learner. */
        @Test
        void countsTheSentencesOfASetNotYetTranslated() {
            UUID done = fixture.translationSet("Finished", other, "PUBLISHED", null);
            UUID only = fixture.translationItem(done, 1);
            fixture.translationAttempt(learner, done, only, "GRADED", 40, daysAgo(3));
            fixture.translationAttempt(learner, set, sentence1, "GRADED", 70, daysAgo(1));
            fixture.translationAttempt(learner, set, sentence2, "QUEUED", null, NOW);
            fixture.translationAttempt(other, set, sentence3, "GRADED", 70, daysAgo(1));

            assertThat(query.untranslatedSentences(learner, List.of(set, done))).containsOnlyKeys(set)
                    .containsEntry(set, 2L);
            assertThat(query.untranslatedSentences(learner, List.of())).isEmpty();
        }
    }

    /** A sectioned practice over {@code parts}, with one section of {@code sectionType} in the given state. */
    private UUID practice(UUID user, UUID exam, Set<UUID> parts, String sectionType, String sectionStatus,
            Instant sectionSubmittedAt) {
        Instant submittedAt = sectionSubmittedAt == null ? NOW : sectionSubmittedAt;
        UUID attempt = UUID.randomUUID();
        jdbc.sql("""
                insert into exam_attempts (id, exam_id, user_id, status, started_at,
                                           expires_at, deadline_at, submitted_at, max_raw_score, question_count,
                                           mode)
                values (:id, :examId, :userId, 'AWAITING_GRADES', :startedAt, :deadline, :deadline,
                        :submittedAt, 9, 1, 'PRACTICE')
                """).param("id", attempt).param("examId", exam).param("userId", user)
                .param("startedAt", SqlTime.at(submittedAt.minusSeconds(600)))
                .param("deadline", SqlTime.at(submittedAt.plusSeconds(86_400)))
                .param("submittedAt", SqlTime.at(submittedAt)).update();
        parts.forEach(part -> jdbc
                .sql("insert into exam_attempt_parts (exam_attempt_id, section_part_id) values (:attempt, :part)")
                .param("attempt", attempt).param("part", part).update());
        section(attempt, sectionType, sectionStatus, sectionSubmittedAt);
        return attempt;
    }

    private void section(UUID attempt, String sectionType, String status, Instant submittedAt) {
        jdbc.sql("""
                insert into attempt_section_results (id, exam_attempt_id, section_type, max_raw_score,
                                                     question_count, status, submitted_at, started_at, expires_at)
                values (:id, :attempt, :type, 9, 1, :status, :submittedAt, :startedAt, :expiresAt)
                """).param("id", UUID.randomUUID()).param("attempt", attempt).param("type", sectionType)
                .param("status", status).param("submittedAt", submittedAt == null ? null : SqlTime.at(submittedAt))
                .param("startedAt", "IN_PROGRESS".equals(status) ? SqlTime.at(NOW) : null)
                .param("expiresAt", "IN_PROGRESS".equals(status) ? SqlTime.at(NOW.plusSeconds(3_600)) : null).update();
    }

    private record Paper(UUID exam, UUID task1, UUID task2, UUID speaking) {
    }

    /** Written here rather than in the fixture: only this test needs an exam, and it needs the barest possible one. */
    private void examAttempt(UUID userId, String status, Instant submittedAt) {
        UUID examId = UUID.randomUUID();
        jdbc.sql("""
                insert into exams (id, title, description, exam_type, target_level, duration_seconds,
                                   max_raw_score, pass_score, status, version_number, created_by_user_id)
                values (:id, 'Mock paper', '', 'MOCK', 'B1', 3600, 200, 100, 'PUBLISHED', 1, :authorId)
                """).param("id", examId).param("authorId", userId).update();

        jdbc.sql("""
                insert into exam_attempts (id, exam_id, user_id, status, started_at,
                                           expires_at, submitted_at, max_raw_score, question_count)
                values (:id, :examId, :userId, :status, :startedAt, :expiresAt, :submittedAt, 200, 100)
                """).param("id", UUID.randomUUID()).param("examId", examId).param("userId", userId)
                .param("status", status).param("startedAt", SqlTime.at(submittedAt))
                .param("expiresAt", SqlTime.at(submittedAt.plusSeconds(3_600)))
                .param("submittedAt", "SCORED".equals(status) ? SqlTime.at(submittedAt) : null).update();
    }
}
