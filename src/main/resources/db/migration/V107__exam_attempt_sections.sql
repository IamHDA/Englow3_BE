-- D-EXAM-1, step 3: an attempt over several sittings. A paper may declare a submission window; its attempts then get a
-- deadline for handing in every section, each section its own clock, and a state of their own while marks are pending.
-- Null everywhere means a single-sitting paper, which behaves exactly as before.
alter table exams
    add column submission_window_seconds integer
        check (submission_window_seconds is null or submission_window_seconds > 0);

-- version: results are written under a row lock, and this catches a writer that forgot it.
alter table exam_attempts
    add column deadline_at timestamptz,
    add column version bigint not null default 0,
    add constraint ck_exam_attempts_deadline check (deadline_at is null or deadline_at > started_at);

-- A row written before this migration came from the scoring path, which writes a section only once it is handed in.
alter table attempt_section_results
    add column status varchar(20) not null default 'SUBMITTED',
    add column started_at timestamptz,
    add column expires_at timestamptz,
    add column submitted_at timestamptz;

update attempt_section_results set submitted_at = created_at;

-- The default is for a backend from before this migration, which does not set the column while a deploy rolls over.
alter table attempt_section_results
    alter column submitted_at set default now(),
    add constraint ck_attempt_section_results_status
        check (status in ('NOT_STARTED', 'IN_PROGRESS', 'SUBMITTED', 'EXPIRED', 'SKIPPED')),
    add constraint ck_attempt_section_results_submitted check ((status = 'SUBMITTED') = (submitted_at is not null)),
    add constraint ck_attempt_section_results_clock
        check (status not in ('IN_PROGRESS', 'EXPIRED') or (started_at is not null and expires_at is not null)),
    add constraint ck_attempt_section_results_clock_order check (expires_at is null or expires_at > started_at);
