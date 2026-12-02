-- D-EXAM-1 keeps the grading report and the per-criterion scores only in answer_gradings, and records a spoken
-- answer under a key derived from the attempt and the question, so V108's copies and ticket table have no owner.
-- Nothing in V108 that the application uses is removed here: grading_revision stays on attempt_answers, as do the
-- queue index and the assignment table (reshaped by V112).

-- An answer handed in and not yet marked is AWAITING_MARKS with nothing awarded; V108's code wrote PENDING with 0.
update attempt_answers
set grading_status = 'AWAITING_MARKS',
    awarded_raw_score = null,
    graded_at = null
where grading_status = 'PENDING';

alter table attempt_answers
    add constraint ck_attempt_answers_grading_status check (grading_status in ('GRADED', 'AWAITING_MARKS'));

alter table attempt_answers
    drop column grading_report,
    drop column prompt_snapshot,
    drop column audio_content_type,
    drop column audio_content_length;

drop table exam_answer_uploads;

drop index idx_exam_section_reconcile;
alter table exam_attempts
    drop column last_reconciled_at;
