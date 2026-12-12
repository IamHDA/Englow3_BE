package com.englow3.exam.query;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;

import com.englow3.exam.entity.SectionType;
import com.englow3.exam.repository.ExamRepository;
import com.englow3.exam.repository.QuestionRepository;
import com.englow3.support.ExamFixture;
import com.englow3.support.LearnerFixture;
import com.englow3.support.PostgresIntegrationTest;
import com.englow3.exam.dto.projection.LearnerExamPaperProjection;

/**
 * The three exam read models, against a real database.
 * <p>
 * Each assembles a five-level tree from five separate reads and stitches it back together in memory. Two things can go
 * wrong there and neither is visible to a mock: the order can be lost between the query and the grouping, and the
 * learner's copy can carry a field only the marker is entitled to.
 */
class ExamPaperQueryIntegrationTest extends PostgresIntegrationTest {

    @Autowired
    private LearnerExamPaperQuery learnerPaper;

    @Autowired
    private AdminExamPaperQuery adminPaper;

    @Autowired
    private ExamGradingQuery grading;

    @Autowired
    private JdbcClient jdbc;

    @Autowired
    private QuestionRepository questions;

    @Autowired
    private ExamRepository examRepo;

    @Autowired
    private ExamBlueprintQuery blueprint;

    private ExamFixture exams;
    private UUID examId;
    private UUID rightOption;

    @BeforeEach
    void setUp() {
        UUID author = new LearnerFixture(jdbc).learner();
        exams = new ExamFixture(jdbc);

        examId = exams.publishedExam("Mock paper", author);
        UUID listening = exams.section(examId, 1, "LISTENING");
        UUID reading = exams.section(examId, 2, "READING");

        UUID partOne = exams.part(listening, 1, "Part 1");
        exams.part(reading, 1, "Part 2");

        UUID set = exams.questionSet(partOne, 1);
        UUID first = exams.question(set, 1, "What did the speaker say?");
        exams.question(set, 2, "Where are they?");

        rightOption = exams.option(first, 1, "The right one", true);
        exams.option(first, 2, "A wrong one", false);
        this.set = set;
    }

    private UUID set;

    @Nested
    class TheLearnersCopy {

        /**
         * The rule this projection exists for. Checked by walking the options rather than by naming a field, because
         * the point is that no correct-answer marker survives anywhere in what is sent - a field added later is covered
         * without anyone remembering to extend this.
         */
        @Test
        void carriesNoMarkerForWhichOptionIsRight() {
            var paper = learnerPaper.load(examId).orElseThrow();

            List<LearnerExamPaperProjection.Option> options = paper.sections().stream()
                    .flatMap(section -> section.parts().stream()).flatMap(part -> part.questionSets().stream())
                    .flatMap(set -> set.questions().stream()).flatMap(question -> question.options().stream()).toList();

            assertThat(options).isNotEmpty();
            for (var component : LearnerExamPaperProjection.Option.class.getRecordComponents()) {
                assertThat(component.getType()).as("component %s", component.getName()).isNotEqualTo(boolean.class);
            }
            assertThat(options).extracting(LearnerExamPaperProjection.Option::content).containsExactly("The right one",
                    "A wrong one");
        }

        /** The paper numbers and limits its questions from how many options are right, never which. */
        @Test
        void countsTheRightOptionsOfEachQuestion() {
            var paper = learnerPaper.load(examId).orElseThrow();

            assertThat(paper.sections().get(0).parts().get(0).questionSets().get(0).questions())
                    .extracting(LearnerExamPaperProjection.Question::correctOptionCount).containsExactly(1, 0);
        }

        /** The tree has to come back in the order it was authored, or question 2 is asked before question 1. */
        @Test
        void keepsEveryLevelOfTheTreeInOrder() {
            var paper = learnerPaper.load(examId).orElseThrow();

            assertThat(paper.sections()).hasSize(2);
            assertThat(paper.sections().get(0).parts()).singleElement()
                    .satisfies(part -> assertThat(part.title()).isEqualTo("Part 1"));
            assertThat(paper.sections().get(0).parts().get(0).questionSets().get(0).questions())
                    .extracting(LearnerExamPaperProjection.Question::orderNo).containsExactly(1, 2);
        }

        /** A section with nothing under it still appears - an empty part of a paper is a fact about the paper. */
        @Test
        void keepsASectionThatHasNothingUnderItYet() {
            var paper = learnerPaper.load(examId).orElseThrow();

            assertThat(paper.sections().get(1).parts()).singleElement()
                    .satisfies(part -> assertThat(part.questionSets()).isEmpty());
        }

        /**
         * The label travels with a written or spoken question and is null on a choice question; no rubric comes along.
         */
        @Test
        void carriesTheTaskTypeOfAProductiveQuestionOnly() {
            UUID writing = exams.questionSet(exams.part(exams.section(examId, 3, "WRITING"), 1, "Task 2"), 1);
            jdbc.sql("""
                    insert into questions (id, question_set_id, question_type, content, difficulty_level, skill_type,
                                           order_no, max_raw_score, explanation, rubric_notes, task_type)
                    values (:id, :set, 'WRITTEN_RESPONSE', 'Give your opinion', 'MEDIUM', 'WRITING', 1, 9, 'None',
                            'Band 7 needs a position', 'TASK_2')
                    """).param("id", UUID.randomUUID()).param("set", writing).update();

            var paper = learnerPaper.load(examId).orElseThrow();

            assertThat(paper.sections().stream().flatMap(section -> section.parts().stream())
                    .flatMap(part -> part.questionSets().stream()).flatMap(set -> set.questions().stream())
                    .collect(java.util.stream.Collectors.toMap(LearnerExamPaperProjection.Question::content,
                            question -> java.util.Optional.ofNullable(question.taskType()))))
                                    .containsEntry("Give your opinion",
                                            java.util.Optional.of(com.englow3.exam.entity.ResponseTaskType.TASK_2))
                                    .containsEntry("What did the speaker say?", java.util.Optional.empty())
                                    .containsEntry("Where are they?", java.util.Optional.empty());
        }

        @Test
        void answersEmptyForAPaperThatDoesNotExist() {
            assertThat(learnerPaper.load(UUID.randomUUID())).isEmpty();
        }
    }

    @Nested
    class TheAuthorsCopy {

        /** The same tree, and here the marker is the point - an author cannot review a key they cannot see. */
        @Test
        void carriesTheAnswerKeyAndTheExplanation() {
            var paper = adminPaper.loadForAdmin(examId).orElseThrow();

            var options = paper.sections().get(0).parts().get(0).questionSets().get(0).questions().get(0).options();

            assertThat(options).filteredOn(option -> option.id().equals(rightOption)).singleElement()
                    .satisfies(option -> {
                        assertThat(option.correct()).isTrue();
                        assertThat(option.explanation()).isNotBlank();
                    });
        }

        @Test
        void answersEmptyForAPaperThatDoesNotExist() {
            assertThat(adminPaper.loadForAdmin(UUID.randomUUID())).isEmpty();
        }
    }

    @Nested
    class Grading {

        /** The marker reads a flat list across the whole paper, in the order the questions are asked. */
        @Test
        void loadsEveryQuestionWithItsKey() {
            var questions = grading.load(examId);

            assertThat(questions).hasSize(2);
            assertThat(questions.get(0).options()).filteredOn(ExamGradingQuery.GradingOption::correct).singleElement()
                    .satisfies(option -> assertThat(option.id()).isEqualTo(rightOption));
        }

        /** A question nobody has given options to yet grades as unanswerable rather than throwing. */
        @Test
        void handsBackAQuestionThatHasNoOptions() {
            var questions = grading.load(examId);

            assertThat(questions.get(1).options()).isEmpty();
        }

        @Test
        void answersEmptyForAPaperWithNoQuestions() {
            UUID empty = exams.publishedExam("Empty paper", new LearnerFixture(jdbc).learner());

            assertThat(grading.load(empty)).isEmpty();
        }
    }

    @Nested
    class WhatPublishingRefuses {

        /** One option, and it the right one, is a question that answers itself - as unfinished as one with none. */
        @Test
        void flagsAQuestionWithASingleOptionAsIncomplete() {
            UUID lonely = exams.question(set, 3, "Only one way to answer");
            exams.option(lonely, 1, "The only one", true);

            assertThat(questions.findIncompleteQuestionOrderNos(examId)).containsExactly(2, 3);
        }

        private void productiveQuestion(UUID writingSet, int orderNo, String type, String taskType) {
            jdbc.sql("""
                    insert into questions (id, question_set_id, question_type, content, difficulty_level, skill_type,
                                           order_no, max_raw_score, explanation, rubric_notes, task_type)
                    values (:id, :set, :type, 'Describe the chart', 'MEDIUM', 'WRITING', :orderNo, 9, 'None',
                            'Band 7 needs a position', :taskType)
                    """).param("id", UUID.randomUUID()).param("set", writingSet).param("type", type)
                    .param("orderNo", orderNo).param("taskType", taskType).update();
        }

        private UUID productiveSet() {
            return exams.questionSet(exams.part(exams.section(examId, 3, "WRITING"), 1, "Task 1"), 1);
        }

        /** An essay has no options and no accepted answers: it is complete once it says which task it is. */
        @Test
        void doesNotFlagAWrittenOrSpokenResponseThatHasItsTaskType() {
            UUID writing = productiveSet();
            productiveQuestion(writing, 10, "WRITTEN_RESPONSE", "TASK_1");
            productiveQuestion(writing, 11, "SPOKEN_RESPONSE", "PART_2");

            assertThat(questions.findIncompleteQuestionOrderNos(examId)).containsExactly(2);
        }

        /** The column allows null for drafts saved before the task type was required, so the paper must refuse them. */
        @Test
        void flagsAWrittenOrSpokenResponseThatHasNoTaskType() {
            UUID writing = productiveSet();
            productiveQuestion(writing, 10, "WRITTEN_RESPONSE", null);
            productiveQuestion(writing, 11, "SPOKEN_RESPONSE", null);
            productiveQuestion(writing, 12, "WRITTEN_RESPONSE", "TASK_2");

            assertThat(questions.findIncompleteQuestionOrderNos(examId)).containsExactly(2, 10, 11);
        }

        /** The blueprint reads each question's task type per part; a part with none reads as empty, not as null. */
        @Test
        void theBlueprintReadsTheTaskTypesOfEachPart() {
            UUID writing = productiveSet();
            productiveQuestion(writing, 10, "WRITTEN_RESPONSE", "TASK_1");
            productiveQuestion(writing, 11, "WRITTEN_RESPONSE", "TASK_2");

            var parts = blueprint.load(examId);

            assertThat(parts).filteredOn(p -> "WRITING".equals(p.skill())).singleElement()
                    .satisfies(p -> assertThat(p.taskTypes()).containsExactlyInAnyOrder("TASK_1", "TASK_2"));
            assertThat(parts).filteredOn(p -> "LISTENING".equals(p.skill())).singleElement()
                    .satisfies(p -> assertThat(p.taskTypes()).isEmpty());
        }

        /** Null and zero both mean no clock; a Listening or Reading section without one is not this rule's business. */
        @Test
        void listsTheWritingAndSpeakingSectionsWithoutAClockInPaperOrder() {
            exams.section(examId, 3, "WRITING");
            UUID timed = exams.section(examId, 4, "SPEAKING");
            exams.section(examId, 5, "SPEAKING");
            jdbc.sql("update exam_sections set time_limit_seconds = 840 where id = :id").param("id", timed).update();
            jdbc.sql("update exam_sections set time_limit_seconds = 0 where exam_id = :id and order_no = 5")
                    .param("id", examId).update();

            assertThat(examRepo.findProductiveSectionTypesWithoutClock(examId)).containsExactly(SectionType.WRITING,
                    SectionType.SPEAKING);
        }
    }
}
