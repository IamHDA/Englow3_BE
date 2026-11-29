-- One row per marking of one answer. A re-marking or an administrator correction is a new
-- row that points at the one it replaces, so what was shown before is never overwritten.
-- answer_id is the caller's reference to the answer; grading owns no foreign key to it.
create table answer_gradings (
    id uuid primary key,
    answer_id uuid not null,
    revision integer not null,
    replaces_id uuid references answer_gradings (id),
    submitted_by uuid not null references users (id) on delete cascade,
    skill varchar(20) not null,
    prompt_snapshot jsonb not null,
    answer_text text,
    audio_object_key varchar(500),
    status varchar(20) not null,
    overall numeric(2, 1),
    report jsonb,
    transcript text,
    error_code varchar(100),
    reviewer_id uuid references users (id) on delete set null,
    note text,
    created_at timestamptz not null,
    graded_at timestamptz,
    constraint ck_answer_gradings_skill check (skill in ('WRITING', 'SPEAKING')),
    constraint ck_answer_gradings_status check (status in ('QUEUED', 'NEEDS_REVIEW', 'COMPLETED', 'FAILED')),
    constraint ck_answer_gradings_answer check (
        (skill = 'WRITING' and answer_text is not null and audio_object_key is null)
        or (skill = 'SPEAKING' and audio_object_key is not null and answer_text is null)),
    constraint ck_answer_gradings_lineage check (revision >= 1 and ((revision = 1) = (replaces_id is null))),
    constraint ck_answer_gradings_result check (
        (status = 'COMPLETED' and report is not null and overall is not null and graded_at is not null)
        or (status <> 'COMPLETED' and report is null and overall is null and graded_at is null)),
    constraint ck_answer_gradings_failure check ((status = 'FAILED') = (error_code is not null)),
    constraint ck_answer_gradings_overall check (
        overall is null or (overall between 0 and 9 and overall * 2 = trunc(overall * 2))),
    constraint ck_answer_gradings_criteria check (
        report is null or jsonb_path_match(report,
            '$.criteria.size() == 4 && !exists($.criteria[*] ? (@.score < 0 || @.score > 9))')),
    constraint ck_answer_gradings_reviewer check (
        reviewer_id is distinct from submitted_by
        and (reviewer_id is null or (note is not null and btrim(note) <> ''))),
    constraint uq_answer_gradings_revision unique (answer_id, revision)
);

-- At most one marking per answer is waiting for a result.
create unique index uq_answer_gradings_open on answer_gradings (answer_id)
    where status in ('QUEUED', 'NEEDS_REVIEW');

-- Who is asked to mark a grading waiting for a person. Reassigning ends the row and adds a
-- new one, so the history of who held it stays.
create table answer_review_assignments (
    id uuid primary key,
    grading_id uuid not null references answer_gradings (id) on delete cascade,
    reviewer_id uuid not null references users (id) on delete cascade,
    assigned_by uuid references users (id) on delete set null,
    note varchar(2000) not null check (btrim(note) <> ''),
    created_at timestamptz not null,
    ended_at timestamptz,
    constraint ck_answer_review_assignments_ended check (ended_at is null or ended_at >= created_at)
);

-- At most one active assignment per grading.
create unique index uq_answer_review_assignments_active on answer_review_assignments (grading_id)
    where ended_at is null;
