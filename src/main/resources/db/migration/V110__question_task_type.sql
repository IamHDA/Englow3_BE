-- Which IELTS task a Writing or Speaking question is (D-EXAM-1): Task 1 describes a chart and Task 2 argues a position,
-- Speaking parts differ too, and the grader marks them differently. The values are the ones assessment_tasks.task_type
-- already uses. The column stays nullable for productive rows as well: draft papers saved since V105 may hold such
-- questions without one, and this migration must not fail on them; Question.create requires it on every new save.
alter table questions
    add column task_type varchar(20);

alter table questions
    add constraint ck_questions_task_type check (
        task_type is null
        or (question_type = 'WRITTEN_RESPONSE' and task_type in ('TASK_1', 'TASK_2'))
        or (question_type = 'SPOKEN_RESPONSE' and task_type in ('PART_1', 'PART_2', 'PART_3')));
