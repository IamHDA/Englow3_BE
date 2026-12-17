-- Exam timing had three sources that could disagree: exams.duration_seconds, every section's time_limit_seconds,
-- and exams.submission_window_seconds, which also decided whether an attempt ran section by section. From here on a
-- section's time limit is the only clock an author sets, a paper's duration is the sum of its sections, and an attempt
-- runs section by section when its paper holds a Writing or Speaking section, under one configured submission window.

-- [1]. A section with no limit takes an even share of what its paper's duration leaves over (one minute at least).
update exam_sections s
   set time_limit_seconds = greatest(60, (e.duration_seconds - coalesce(t.timed, 0)) / t.untimed)
  from exams e,
       (select exam_id, sum(time_limit_seconds) as timed,
               count(*) filter (where time_limit_seconds is null) as untimed
          from exam_sections
         group by exam_id) t
 where s.time_limit_seconds is null
   and e.id = s.exam_id
   and t.exam_id = s.exam_id;

alter table exam_sections
    alter column time_limit_seconds set not null,
    add constraint ck_exam_sections_time_limit check (time_limit_seconds > 0);

-- [2]. The paper's duration and submission window are no longer stored.
alter table exams
    drop column duration_seconds,
    drop column submission_window_seconds;

-- [3]. deadline_at always equalled expires_at and only marked an attempt as sectioned: say so directly.
alter table exam_attempts
    add column sectioned boolean not null default false;

update exam_attempts set sectioned = true where deadline_at is not null;

alter table exam_attempts
    drop constraint if exists ck_exam_attempts_deadline,
    drop column deadline_at;
