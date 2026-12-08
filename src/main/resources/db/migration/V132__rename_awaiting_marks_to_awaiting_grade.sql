-- One word for "not graded yet": an answer is AWAITING_GRADE, matching its attempt's AWAITING_GRADES.
alter table attempt_answers drop constraint ck_attempt_answers_grading_status;

update attempt_answers
set grading_status = 'AWAITING_GRADE'
where grading_status = 'AWAITING_MARKS';

alter table attempt_answers
    add constraint ck_attempt_answers_grading_status check (grading_status in ('GRADED', 'AWAITING_GRADE'));
