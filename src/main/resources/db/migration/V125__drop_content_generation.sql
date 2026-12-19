-- Making content with AI from the back office ("Tạo đề bằng AI") is taken out of the product. Papers it already wrote are
-- ordinary exams created by the staff member who asked and stay where they are, drafts or not; only the requests that
-- tracked the steps go. Jobs of the removed kind are deleted first: the job type is stored by name, and a row the code
-- no longer has a name for could not be read by the queue.
delete from ai_jobs where job_type = 'CONTENT_GENERATION';

drop table generation_requests;
