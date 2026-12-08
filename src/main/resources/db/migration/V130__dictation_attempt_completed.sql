-- Dictation records whether an attempt cleared its sentence, so progress reads the outcome instead of applying
-- dictation's pass mark itself. 80 is DictationScorer.COMPLETION_THRESHOLD when this ran; later changes to it do not
-- rewrite past attempts.
alter table dictation_attempts add column completed boolean;
update dictation_attempts set completed = accuracy_percent >= 80;
alter table dictation_attempts alter column completed set not null;
