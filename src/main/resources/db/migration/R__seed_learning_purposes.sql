-- Retired by V121: the learning purposes are the LearningPurpose enum now, and the learning_purposes table is gone.
--
-- The file stays because Flyway has already applied it everywhere: deleting it would make every existing database
-- fail validation with "applied migration not resolved locally". A repeatable migration is re-run whenever its
-- content changes, so this version runs once more - after V121 - and does nothing.
select 1;
