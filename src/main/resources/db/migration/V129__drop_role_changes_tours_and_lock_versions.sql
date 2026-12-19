-- Role changes are no longer audited: the history table, and the reason an administrator had to give, go.
drop table user_role_changes;

-- Whether the guided tour has been seen is one column on the user. Each role has its own tour, so a role change clears
-- it; a completion recorded for the role the user holds now carries over.
alter table users add column tour_completed_at timestamptz;
update users u
set tour_completed_at = (select min(t.completed_at)
                           from user_tour_completions t
                          where t.user_id = u.id and t.role = u.role);
drop table user_tour_completions;

-- Optimistic-lock counters with no reader: every writer of these rows takes the row lock (select ... for update)
-- instead. The versions an editor sends back to detect a stale screen (blog posts, flashcard sets, dictation lessons,
-- exam authoring, support tickets, tutor resources and policy) stay.
alter table users drop column version;
alter table exam_attempts drop column version;
alter table learning_roadmaps drop column version;
