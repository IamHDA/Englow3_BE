-- Quizzes are taken out of the product. A learner's daily practice is flashcards and dictation, and every test is an
-- exam paper: a certificate learner sits mock papers, a learner aiming at a level sits the LEVEL_CHECK paper at the end
-- of each roadmap stage. Roadmap items that scheduled a quiz go, and the kind with them; the stage they were in keeps
-- its other items and its milestone. A tutor conversation opened on a quiz question loses that link and stays an
-- ordinary conversation; only a conversation about an exam question still carries one.
delete from roadmap_items where content_kind = 'QUIZ';

alter table roadmap_items drop constraint roadmap_items_content_kind_check;
alter table roadmap_items add constraint roadmap_items_content_kind_check
    check (content_kind in ('FLASHCARD_SET', 'DICTATION_LESSON', 'EXAM_PART'));

alter table tutor_conversations drop constraint tutor_single_study_context;
alter table tutor_conversations drop constraint ck_tutor_quiz_context_pair;
alter table tutor_conversations drop column quiz_attempt_id;
alter table tutor_conversations drop column quiz_question_id;

drop table quiz_attempt_answers;
drop table quiz_attempts;
drop table quiz_question_pairs;
drop table quiz_question_tokens;
drop table quiz_question_options;
drop table quiz_questions;
drop table quizzes;
