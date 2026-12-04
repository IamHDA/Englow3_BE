-- Columns that nothing reads, each a second copy of a value kept elsewhere or of nothing at all.

-- Never written since the placement flow became the level check: a measured level is stored on learner_profiles
-- (current_level, level_check_attempt_id, level_measured_at). Null on every row.
alter table exam_attempts drop column assessed_level;

-- A published paper cannot be edited (Exam.updateDraft / requireEditable), so exams.version_number stays 1 for good and
-- this copy of it on every attempt never says anything. If paper versioning is built later, it needs its own design
-- (what a sat paper's results point at once the paper changes), not a counter that has never moved.
alter table exam_attempts drop column exam_version_number;

-- Written on every review and read by nothing. Every rating is already in flashcard_review_logs with its time, so the
-- latest one is the newest log row for the card.
alter table flashcard_reviews drop column last_rating;
