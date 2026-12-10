-- as#4: who saved the current answer (the token's `sub`), so the Designated Officer sees which answers an analyst gave.
-- Null for answers saved before this migration: their author is in the audit trail only.
ALTER TABLE assessment.answer ADD COLUMN answered_by text CHECK (char_length(answered_by) <= 255);
