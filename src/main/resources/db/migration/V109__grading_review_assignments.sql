-- The prompt's author is the default reviewer of an answer nobody was assigned. Optional: an
-- answer without a known author is marked by its assigned reviewer or an administrator, and
-- erasing the author's account must not delete the learner's gradings.
alter table answer_gradings
    add column prompt_author_id uuid references users (id) on delete set null;

-- Who is asked to mark a grading. Moving it ends the row and adds a new one, so the history of
-- who held it stays. A reviewer or assigner whose account is erased leaves the row in place.
create table answer_review_assignments (
    id uuid primary key,
    grading_id uuid not null references answer_gradings (id) on delete cascade,
    reviewer_id uuid references users (id) on delete set null,
    assigned_by uuid references users (id) on delete set null,
    note varchar(2000) not null,
    created_at timestamptz not null,
    ended_at timestamptz,
    constraint ck_answer_review_assignments_note check (btrim(note) <> ''),
    constraint ck_answer_review_assignments_ended check (ended_at is null or ended_at >= created_at)
);

-- At most one active assignment per grading.
create unique index uq_answer_review_assignments_active on answer_review_assignments (grading_id)
    where ended_at is null;
