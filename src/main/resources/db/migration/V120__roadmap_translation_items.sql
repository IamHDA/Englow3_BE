-- A roadmap can schedule translation practice: content_kind TRANSLATION_SET, content_id a translation_sets row
-- (owned by translation; roadmap only reads it, see docs/module-map.md). The other kinds are as V117 left them.
alter table roadmap_items drop constraint roadmap_items_content_kind_check;
alter table roadmap_items add constraint roadmap_items_content_kind_check
    check (content_kind in ('FLASHCARD_SET', 'DICTATION_LESSON', 'QUIZ', 'SPEAKING_PROMPT', 'EXAM_PART',
                            'TRANSLATION_SET'));
