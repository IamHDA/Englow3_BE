-- The flag says the attempt reached the pass mark for its sentence, not that a lesson is finished.
alter table dictation_attempts rename column completed to passed;
