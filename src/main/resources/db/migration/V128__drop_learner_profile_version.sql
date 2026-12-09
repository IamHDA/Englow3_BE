-- The profile's writers lock its row instead (LearnerProfileRepository.lockByUserId): a level measurement and an
-- onboarding answer then wait for each other rather than one failing, so the optimistic-lock counter has no reader.
alter table learner_profiles drop column version;
