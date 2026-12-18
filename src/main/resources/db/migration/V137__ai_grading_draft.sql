-- The AI no longer finishes a Writing or Speaking grading on its own: it leaves a draft (what it would mark) and the
-- grading waits in the review queue until a teacher confirms or replaces it. The draft sits beside the real result,
-- so ck_answer_gradings_result is untouched: a grading that is not COMPLETED still has no report and no overall, and
-- nothing the learner can read changes. The draft is kept after the teacher decides, so the AI's mark can be compared
-- with the teacher's.
alter table answer_gradings
    add column ai_overall numeric(2, 1),
    add column ai_report jsonb,
    add column ai_transcript text,
    add column ai_drafted_at timestamptz;

alter table answer_gradings
    add constraint ck_answer_gradings_ai_draft check (
        (ai_report is null and ai_overall is null and ai_drafted_at is null)
        or (ai_report is not null and ai_overall is not null and ai_drafted_at is not null)),
    add constraint ck_answer_gradings_ai_overall check (
        ai_overall is null or (ai_overall between 0 and 9 and ai_overall * 2 = trunc(ai_overall * 2))),
    add constraint ck_answer_gradings_ai_criteria check (
        ai_report is null or jsonb_path_match(ai_report,
            '$.criteria.size() == 4 && !exists($.criteria[*] ? (@.score < 0 || @.score > 9))'));
