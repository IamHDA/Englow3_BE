-- Leftovers from the first schema.
--
-- exams.version_number was set to 1 on insert and never moved: nothing incremented it, nothing read it but the
-- responses that echoed it. Concurrent edits are caught by authoring_version, which does move. A published-revision
-- counter, if one is ever needed, should be designed then rather than kept as a column that only ever says 1.
alter table exams drop column version_number;

-- metadata jsonb on section_parts, question_sets and questions was never mapped or read by the application. Only the
-- data pipeline wrote it: provenance ids from the generator batches, a CEFR tag on placement questions, and the TOEIC
-- Listening transcripts that data_pipeline/generators/record_toeic_listening.py re-records from. Those transcripts
-- were exported to a file before this ran, and that script reads the file, never the database. Anything a screen
-- needs later should get a real, typed column rather than a bag nobody checks.
alter table section_parts drop column metadata;
alter table question_sets drop column metadata;
alter table questions drop column metadata;

-- learning_purposes was a lookup table written only by the repeatable seed migration, so changing the list needed a
-- deploy either way, and every caller had to look up which row was CERTIFICATE before it could tell a certificate
-- learner apart. The list is now the LearningPurpose enum; user_learning_purposes keeps the name, guarded by a check
-- constraint in place of the foreign key.
alter table user_learning_purposes add column purpose varchar(30);

update user_learning_purposes ulp
set purpose = lp.purpose_code
from learning_purposes lp
where lp.id = ulp.learning_purpose_id;

-- No row is deleted to make the constraint fit. The seed only ever held these six codes, so an unknown one would mean
-- data this migration does not understand, and failing here is better than dropping a learner's choice without a word.
alter table user_learning_purposes
    alter column purpose set not null,
    add constraint ck_user_learning_purposes_purpose
        check (purpose in ('CERTIFICATE', 'COMMUNICATION', 'WORK', 'STUDY_ABROAD', 'SCHOOL', 'TRAVEL')),
    drop constraint user_learning_purposes_pkey;

drop index idx_user_learning_purposes_learning_purpose_id;
alter table user_learning_purposes drop column learning_purpose_id;
alter table user_learning_purposes add primary key (user_id, purpose);

drop table learning_purposes;
