-- A learner with several purposes says which one comes first; it decides which level-check paper they sit. It describes
-- the learner's own choice, so it lives on that choice's row in user_learning_purposes; the purpose list itself stays
-- the LearningPurpose enum.
alter table user_learning_purposes add column is_primary boolean not null default false;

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

-- A level-check paper may be written for the learners of one purpose (work, ...); null is the general paper every
-- learner can sit. Certificate learners take the placement test, so no paper is meant for that purpose.
alter table exams
    add column learning_purpose varchar(30),
    add constraint ck_exams_learning_purpose
        check (learning_purpose is null
               or (exam_type = 'LEVEL_CHECK'
                   and learning_purpose in ('COMMUNICATION', 'WORK', 'STUDY_ABROAD', 'SCHOOL', 'TRAVEL')));
