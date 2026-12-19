-- Three features are taken out of the product, and the moderation log with them. Every table dropped here was empty in
-- the shared database when this was written; the statements still carry over what matters in case one is not.

-- The reason a post is down, for its author. It used to be looked up as the latest HIDE or REMOVE row of
-- blog_moderation_actions; it now lives on the post, written by the hide or removal and cleared by a restore. Reasons
-- a moderator gives otherwise stay where they already were: the resolution note of the reports the action closed.
alter table blog_posts add column moderation_note varchar(500);

update blog_posts p
   set moderation_note = latest.reason
  from (select distinct on (target_id) target_id, reason
          from blog_moderation_actions
         where target_type = 'POST' and action in ('HIDE', 'REMOVE')
         order by target_id, created_at desc, id desc) latest
 where latest.target_id = p.id
   and p.status in ('HIDDEN', 'REMOVED');

-- Only a post that is down has a note to show, and a note says something. A post that is down may have none: one taken
-- down before this column existed, whose reason was never recorded.
alter table blog_posts add constraint ck_blog_posts_moderation_note
    check (moderation_note is null or (status in ('HIDDEN', 'REMOVED') and btrim(moderation_note) <> ''));

-- The audit log of moderation. Nothing but the moderation screens read it, and what a moderator needs to see about a
-- post or comment - its reports, who closed them and why - is on the reports themselves.
drop table blog_moderation_actions;

-- Paid plans and PayOS checkout. There is one plan: every learner gets the same daily AI allowance
-- (AI_DAILY_REQUEST_LIMIT).
drop table payment_receipts;
drop table payment_orders;
drop table user_subscriptions;

-- Translation practice and pronunciation practice (Speaking prompts read aloud and scored word by word). IELTS
-- Speaking in exams is untouched: its recordings are attempt_answers rows, transcribed and graded by ANSWER_GRADING.
delete from ai_jobs where job_type in ('SPEECH_ASSESSMENT', 'TRANSLATION_ASSESSMENT');
delete from roadmap_items where content_kind in ('SPEAKING_PROMPT', 'TRANSLATION_SET');

alter table roadmap_items drop constraint roadmap_items_content_kind_check;
alter table roadmap_items add constraint roadmap_items_content_kind_check
    check (content_kind in ('FLASHCARD_SET', 'DICTATION_LESSON', 'QUIZ', 'EXAM_PART'));

drop table translation_attempts;
drop table translation_items;
drop table translation_sets;

drop table speaking_attempt_words;
drop table speaking_attempts;
drop table speaking_prompts;
