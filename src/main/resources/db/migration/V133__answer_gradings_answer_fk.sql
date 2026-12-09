-- Every grading marks an exam answer: ExamSectionHandInService saves the attempt_answers row before it asks grading
-- to mark it, in the same transaction. This supersedes V106's "grading owns no foreign key to it". Account erasure
-- deletes attempt_answers before users, so the key cascades; uq_answer_gradings_revision already indexes answer_id.
alter table answer_gradings
    add constraint fk_answer_gradings_answer
        foreign key (answer_id) references attempt_answers (id) on delete cascade;
