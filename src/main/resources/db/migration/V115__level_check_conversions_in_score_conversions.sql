-- D-EXAM-1, step 5b: the roadmap's level check is a scored attempt of the LEVEL_CHECK exam paper, and score conversion
-- lives in score_conversions only. The roadmap turns each section's share of its points into a CEFR band with the rows
-- this migration adds; level_check_conversions and speaking_level_conversions are no longer read (step 7 drops them).
--
-- A row without a certificate is a percentage-to-CEFR row:
--   certificate_type, certificate_variant  null
--   section_type                           READING (vocabulary and grammar), LISTENING or SPEAKING
--   raw_score_from .. raw_score_to         the whole percentages of the section's points the band covers; the lookup
--                                          takes the highest raw_score_from at or below the percentage, so a
--                                          fractional percentage between two rows belongs to the lower one
--   converted_score                        the band as a number, A1 = 1 ... C2 = 6, the scale the level check averages on
--   cefr_level                             the band
--   effective_from                         as for any other row: the newest set in force on the scoring date applies
-- A later effective_from replaces a set without changing results already recorded.
--
-- Speaking: its section's points are the graded band as a share of the 9-band scale, so a band converts to
-- band / 9 * 100 percent. Floors are rounded down; bands move in halves, so the rounding never moves a band.
--
-- learner_profiles.level_check_id has no foreign key (V076) and now holds the id of the level-check exam attempt, as
-- roadmap_milestones.result_exam_attempt_id does for a level-check milestone; nothing to change there.

alter table score_conversions
    alter column certificate_type drop not null;

-- uq_score_conversions treats NULLs as equal, so it already keeps these rows unique per section, floor and date.
alter table score_conversions
    add constraint ck_score_conversions_certificate_less check (
        certificate_type is not null
        or (certificate_variant is null and section_type is not null
            and cefr_level is not null and cefr_level in ('A1', 'A2', 'B1', 'B2', 'C1', 'C2')));

insert into score_conversions (certificate_type, certificate_variant, section_type, raw_score_from, raw_score_to,
                               converted_score, cefr_level, effective_from, source_reference)
select null, null, c.section_type, floor(c.min_percent)::int,
       coalesce(lead(floor(c.min_percent)::int) over bands - 1, 100),
       array_position(array['A1', 'A2', 'B1', 'B2', 'C1', 'C2'], c.cefr_level), c.cefr_level,
       (c.effective_from at time zone 'UTC')::date, 'Moved from level_check_conversions (V077) by V114'
  from level_check_conversions c
window bands as (partition by c.section_type, c.effective_from order by c.min_percent);

insert into score_conversions (certificate_type, certificate_variant, section_type, raw_score_from, raw_score_to,
                               converted_score, cefr_level, effective_from, source_reference)
select null, null, 'SPEAKING', floor(s.min_overall * 100 / 9)::int,
       coalesce(lead(floor(s.min_overall * 100 / 9)::int) over bands - 1, 100),
       array_position(array['A1', 'A2', 'B1', 'B2', 'C1', 'C2'], s.cefr_level), s.cefr_level,
       (s.effective_from at time zone 'UTC')::date, 'Moved from speaking_level_conversions (V075) by V114'
  from speaking_level_conversions s
window bands as (partition by s.effective_from order by s.min_overall);
