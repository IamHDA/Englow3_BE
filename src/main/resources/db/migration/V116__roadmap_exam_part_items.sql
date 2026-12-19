-- D-EXAM-1, step 5d: a roadmap's Writing/Speaking items are parts of IELTS exam papers (content_kind EXAM_PART,
-- content_id = section_parts.id) instead of assessment_tasks. ASSESSMENT_TASK stays allowed so rows already written
-- still load; the application skips them and no new plan writes one (step 7 removes the kind).
alter table roadmap_items drop constraint roadmap_items_content_kind_check;
alter table roadmap_items add constraint roadmap_items_content_kind_check
    check (content_kind in ('FLASHCARD_SET', 'DICTATION_LESSON', 'QUIZ', 'SPEAKING_PROMPT', 'ASSESSMENT_TASK',
                            'EXAM_PART'));
