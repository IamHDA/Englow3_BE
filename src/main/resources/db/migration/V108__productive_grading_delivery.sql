-- Grading owns assignments; exam keeps the answer and its applied result revision.
create table answer_review_assignments (
    id uuid primary key,
    grading_id uuid not null references answer_gradings(id) on delete cascade,
    reviewer_id uuid not null references users(id),
    assigned_by uuid not null references users(id),
    note varchar(2000) not null,
    created_at timestamptz not null,
    released_at timestamptz,
    constraint ck_answer_assignment_note check (btrim(note) <> '')
);
create unique index uq_answer_review_assignment_active on answer_review_assignments(grading_id) where released_at is null;
create index idx_answer_review_assignment_reviewer on answer_review_assignments(reviewer_id) where released_at is null;
create index idx_answer_gradings_queue on answer_gradings(status, created_at, id);
alter table attempt_answers add column grading_revision integer not null default 0,
    add column prompt_snapshot jsonb,
    add column grading_report jsonb,
    add column audio_content_type varchar(50),
    add column audio_content_length bigint;
create table exam_answer_uploads (
    id uuid primary key,
    attempt_id uuid not null references exam_attempts(id) on delete cascade,
    question_id uuid not null references questions(id),
    user_id uuid not null references users(id) on delete cascade,
    object_key varchar(500) not null unique,
    sealed_object_key varchar(500) unique,
    sealed_at timestamptz,
    maximum_seconds integer not null check (maximum_seconds between 1 and 300),
    content_type varchar(50) not null,
    content_length bigint not null check (content_length between 44 and 10485760),
    created_at timestamptz not null,
    consumed_at timestamptz
);
create index idx_exam_answer_uploads_attempt on exam_answer_uploads(attempt_id);
alter table exam_attempts add column last_reconciled_at timestamptz;
create index idx_exam_section_reconcile on exam_attempts(last_reconciled_at,started_at) where deadline_at is not null;
insert into grading_criteria(certificate_type,section_type,criterion_code,display_name,max_score,weight,order_no)
select certificate,skill,code,code,9,1,ordinal from
 (values('IELTS'),('TOEIC'),('GENERAL')) certificates(certificate) cross join
 (values('WRITING','TASK_RESPONSE',1),('WRITING','COHERENCE_COHESION',2),('WRITING','LEXICAL_RESOURCE',3),('WRITING','GRAMMATICAL_RANGE',4),
 ('SPEAKING','FLUENCY_COHERENCE',1),('SPEAKING','LEXICAL_RESOURCE',2),('SPEAKING','GRAMMATICAL_RANGE',3),('SPEAKING','PRONUNCIATION',4)) criteria(skill,code,ordinal)
on conflict(certificate_type,section_type,criterion_code) do nothing;
