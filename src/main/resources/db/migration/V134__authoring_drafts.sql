-- Server-side autosave of a content editor (exam, flashcard set, dictation lesson). One row per (author, content); a
-- null content_id is the content the author is still creating. content_id and author_user_id are plain UUIDs with no
-- foreign key: the content lives in three other modules, and a draft outlives neither of them for long (see the
-- 30-day cleanup).
create table authoring_drafts (
    id uuid primary key,
    content_type varchar(32) not null
        check (content_type in ('EXAM', 'FLASHCARD_SET', 'DICTATION_LESSON')),
    content_id uuid,
    author_user_id uuid not null,
    document jsonb not null check (jsonb_typeof(document) = 'object'),
    version bigint not null default 0 check (version >= 0),
    saved_at timestamptz not null
);

-- A unique index treats nulls as distinct, so "one draft per author and content" takes one index for saved content
-- and one for the not-yet-created content.
create unique index uq_authoring_draft_content
    on authoring_drafts (author_user_id, content_type, content_id) where content_id is not null;
create unique index uq_authoring_draft_new
    on authoring_drafts (author_user_id, content_type) where content_id is null;
-- discardAll(type, contentId) removes every author's draft of one content.
create index idx_authoring_draft_of_content
    on authoring_drafts (content_type, content_id) where content_id is not null;
-- The daily cleanup.
create index idx_authoring_draft_saved_at on authoring_drafts (saved_at);
