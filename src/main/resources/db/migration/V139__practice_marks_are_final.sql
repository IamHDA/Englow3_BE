-- A practice answer's AI mark is its result at once; a full sitting's stays a draft until a teacher confirms it
-- (app.grading.ai-requires-review). Which one an answer is, is decided when it is handed in.
alter table answer_gradings
    add column ai_final boolean not null default false;
