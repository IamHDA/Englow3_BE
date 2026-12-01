alter table dictation_attempts
    add column client_submission_id uuid;

-- Null keys preserve the old-client behavior; keyed submissions are unique per learner.
create unique index uq_dictation_attempts_user_submission_id
    on dictation_attempts (user_id, client_submission_id);
