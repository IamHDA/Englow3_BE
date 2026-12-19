-- attempt_answers.feedback (V020) was never written or read: no entity field maps it, and a Writing or Speaking
-- answer's feedback lives in grading's answer_gradings.report, one row per grading revision (V108, V114).
alter table attempt_answers drop column if exists feedback;
