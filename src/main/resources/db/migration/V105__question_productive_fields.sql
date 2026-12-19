-- Writing and Speaking prompts become ordinary questions of a paper (D-EXAM-1, step 1). A WRITTEN_RESPONSE or
-- SPOKEN_RESPONSE question is graded against a rubric rather than an answer key, so it carries the rubric notes and
-- sample answer assessment_tasks holds today; only a written one has a minimum word count. The Task 1 chart reuses the
-- image_object_key of the part or question set, so there is no image column here.
alter table questions
    add column rubric_notes text,
    add column sample_answer text,
    add column minimum_words integer;

alter table questions
    add constraint ck_questions_productive_fields check (
        question_type in ('WRITTEN_RESPONSE', 'SPOKEN_RESPONSE')
        or (rubric_notes is null and sample_answer is null and minimum_words is null)),
    add constraint ck_questions_minimum_words check (
        minimum_words is null or (question_type = 'WRITTEN_RESPONSE' and minimum_words between 1 and 1000));
