-- The prompt's author is the default reviewer of an answer nobody was assigned. Optional: an
-- answer without a known author is marked by its assigned reviewer or an administrator, and
-- erasing the author's account must not delete the learner's gradings.
alter table answer_gradings
    add column prompt_author_id uuid references users (id) on delete set null;

-- Who is asked to mark a grading. V108 created this table in a shape that does not fit how it is used:
-- it is reshaped here instead of created. Moving a grading ends the row and adds a new one, so the history
-- of who held it stays; a reviewer or assigner whose account is erased leaves the row in place.
alter table answer_review_assignments
    rename column released_at to ended_at;

alter table answer_review_assignments
    alter column reviewer_id drop not null,
    alter column assigned_by drop not null;

alter table answer_review_assignments
    drop constraint answer_review_assignments_reviewer_id_fkey,
    drop constraint answer_review_assignments_assigned_by_fkey;

alter table answer_review_assignments
    add constraint answer_review_assignments_reviewer_id_fkey
        foreign key (reviewer_id) references users (id) on delete set null,
    add constraint answer_review_assignments_assigned_by_fkey
        foreign key (assigned_by) references users (id) on delete set null;

alter table answer_review_assignments
    rename constraint ck_answer_assignment_note to ck_answer_review_assignments_note;

-- A row cannot end before it began. Settle any such row first so the constraint can be added.
update answer_review_assignments
set ended_at = created_at
where ended_at < created_at;

alter table answer_review_assignments
    add constraint ck_answer_review_assignments_ended check (ended_at is null or ended_at >= created_at);

-- At most one active assignment per grading. The partial predicate follows the renamed column.
alter index uq_answer_review_assignment_active rename to uq_answer_review_assignments_active;

-- A reviewer's active assignments. V108's index is kept for the review queue, under the table's plural name.
alter index idx_answer_review_assignment_reviewer rename to idx_answer_review_assignments_reviewer;
-- idx_answer_gradings_queue from V108 is kept as well: the review queue reads the gradings by status and age.
