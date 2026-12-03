-- D-EXAM-1, step 7: the old `assessment` module and the IELTS full test are gone. Writing and Speaking are questions of
-- an exam paper, answered in attempt_answers and marked by `grading` (answer_gradings, answer_review_assignments); a
-- full IELTS test is one four-section paper; the level check is an attempt of a LEVEL_CHECK paper whose sections the
-- roadmap converts with score_conversions. Nothing reads the tables below any more, and the environments have no
-- learner data worth keeping (docs/decisions.md, D-EXAM-1), so they are dropped rather than migrated.
--
-- No CASCADE on purpose: if a foreign key from a table this migration keeps still pointed at one of these, the drop
-- would fail loudly instead of silently taking that table's rows with it.

-- Rows that only the removed code could read.
delete from roadmap_items where content_kind = 'ASSESSMENT_TASK';
delete from ai_jobs where job_type = 'PRODUCTIVE_ASSESSMENT';

-- Per-criterion marks live in answer_gradings.report; the criteria themselves are in grading.helper.GradingRubric.
drop table attempt_answer_criterion_scores;
drop table grading_criteria;

-- IELTS full test: bands, component bindings, sittings, then the test itself.
drop table full_test_band_revisions;
drop table full_test_component_attempts;
drop table full_test_sittings;
drop table full_tests;

-- Productive assessment: reads, assignments, reviews and attempts hang off the task. assessment_result_reads was not
-- on the decision's list but is a child of assessment_attempts and held nothing else.
drop table assessment_result_reads;
drop table assessment_assignments;
drop table assessment_reviews;
drop table assessment_attempts;
drop table assessment_tasks;

-- Level check and score conversion: replaced by a LEVEL_CHECK exam attempt and score_conversions (V115 copied the
-- conversion rows across).
drop table level_checks;
drop table level_check_weights;
drop table level_check_conversions;
drop table speaking_level_conversions;

-- A roadmap item no longer names an assessment task.
alter table roadmap_items drop constraint roadmap_items_content_kind_check;
alter table roadmap_items add constraint roadmap_items_content_kind_check
    check (content_kind in ('FLASHCARD_SET', 'DICTATION_LESSON', 'QUIZ', 'SPEAKING_PROMPT', 'EXAM_PART'));

-- A milestone no longer names a full test, its sitting or a level_checks row. A mock milestone still keeps exam_id
-- nullable: a row written before D-EXAM-1 named a full test and has no paper, which the roadmap reads and never
-- passes until a replan replaces it.
alter table roadmap_milestones drop constraint ck_roadmap_milestone_kind;
alter table roadmap_milestones
    drop column full_test_id,
    drop column result_full_test_sitting_id,
    drop column result_level_check_id;
alter table roadmap_milestones add constraint ck_roadmap_milestone_kind check (
    (kind = 'CERTIFICATE_MOCK' and required_score is not null)
    or (kind = 'LEVEL_CHECK' and required_level is not null));

-- A generation request produces one exam paper; it has no separate task drafts or full test.
alter table generation_requests
    drop column task_ids,
    drop column full_test_id;

-- A tutor conversation links a completed exam attempt (and question) or a quiz question, not an assessment attempt.
alter table tutor_conversations drop constraint tutor_single_study_context;
alter table tutor_conversations drop column assessment_attempt_id;
alter table tutor_conversations add constraint tutor_single_study_context check (
    (case when quiz_attempt_id is not null then 1 else 0 end)
  + (case when exam_attempt_id is not null then 1 else 0 end) <= 1);

-- The level check a measured level came from is an exam attempt (V115); the column says so.
alter table learner_profiles rename column level_check_id to level_check_attempt_id;
