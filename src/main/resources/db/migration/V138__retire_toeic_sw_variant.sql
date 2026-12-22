-- D-EXAM-1 (2026-11-29) took the TOEIC Speaking & Writing variant out of CertificateVariant, believing no row used it.
-- One archived paper still does ("TOEIC Speaking & Writing Practice 01", variant 'SW'), and a variant the enum no longer
-- names makes Hibernate throw while loading that exam: every learner who sat it got a 500 on their exam history.
-- A retired variant leaves the paper with no variant, as a paper with no certificate has. Its attempts and marks stay.
update exams
   set certificate_variant = null
 where certificate_variant = 'SW';

-- So the column cannot drift from the enum again: a new variant needs a migration along with the enum value.
alter table exams
    add constraint ck_exams_certificate_variant check (
        certificate_variant is null or certificate_variant in ('LR', 'ACADEMIC', 'GENERAL'));
