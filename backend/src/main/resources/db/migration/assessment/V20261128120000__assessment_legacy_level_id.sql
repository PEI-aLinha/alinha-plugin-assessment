-- Legacy non-NIS2 assessments stored a MAX_LEVEL enum placeholder ('HIGH'), not a level id of their
-- catalogue. They had every level in scope, so make the column nullable and clear those placeholders:
-- Questionnaire reads a null ceiling as the top of the catalogue's own level scale.
alter table assessment.assessment alter column max_level drop not null;
update assessment.assessment set max_level = null where framework <> 'nis2-qnrcs';
