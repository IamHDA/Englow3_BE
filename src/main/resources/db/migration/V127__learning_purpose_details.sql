-- A learner who studies for work says which field they work in, and a learner with several purposes says which one
-- comes first. Both describe the learner's own choice, so they live on that choice's row in user_learning_purposes; the
-- purpose list itself stays the LearningPurpose enum.
alter table user_learning_purposes
    add column is_primary boolean not null default false,
    add column work_field varchar(30),
    add column work_field_other varchar(100);

-- Learners who already chose: the first purpose in the enum's order leads until they answer again.
update user_learning_purposes ulp
set is_primary = true
where ulp.purpose = (select p.purpose
                       from user_learning_purposes p
                      where p.user_id = ulp.user_id
                      order by array_position(array ['CERTIFICATE', 'COMMUNICATION', 'WORK', 'STUDY_ABROAD',
                                                     'SCHOOL', 'TRAVEL']::varchar[], p.purpose)
                      limit 1);

create unique index uq_user_learning_purposes_primary on user_learning_purposes (user_id) where is_primary;

-- A field belongs to the work purpose only, and the free-text one to the "other" field only. Learners who chose work
-- before this column existed have none yet; onboarding asks for it the next time they save their purposes.
alter table user_learning_purposes
    add constraint ck_user_learning_purposes_work_field
        check (work_field is null
               or (purpose = 'WORK' and work_field in ('IT', 'BUSINESS', 'HOSPITALITY', 'HEALTHCARE', 'FINANCE',
                                                      'ENGINEERING', 'EDUCATION', 'OTHER'))),
    add constraint ck_user_learning_purposes_work_field_other
        check (work_field_other is null or (work_field = 'OTHER' and length(btrim(work_field_other)) > 0));

-- A level-check paper may be written for the learners of one purpose (travel, work, ...); null is the general paper
-- every learner can sit. Certificate learners take the placement test, so no paper is meant for that purpose.
alter table exams
    add column learning_purpose varchar(30),
    add constraint ck_exams_learning_purpose
        check (learning_purpose is null
               or (exam_type = 'LEVEL_CHECK'
                   and learning_purpose in ('COMMUNICATION', 'WORK', 'STUDY_ABROAD', 'SCHOOL', 'TRAVEL')));
