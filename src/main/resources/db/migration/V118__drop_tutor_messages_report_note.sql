-- tutor_messages.report_note predates tutor_reports (V060), which keeps the learner's reason as learner_note together with
-- the snapshot a reviewer works from. Since then the column was written on every report and read by nothing: the
-- review queue and the data export both read tutor_reports. Two copies of one note could only drift apart.
alter table tutor_messages drop column report_note;
