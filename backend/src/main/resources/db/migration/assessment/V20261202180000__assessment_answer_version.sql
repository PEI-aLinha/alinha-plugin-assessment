-- as#38: each change of an answer bumps its version, so a save from a stale tab can be refused (409).
-- Rows saved before this migration count as their first version.
ALTER TABLE assessment.answer ADD COLUMN version integer NOT NULL DEFAULT 1;
