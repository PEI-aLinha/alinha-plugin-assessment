-- The consultant's optional message to the client, written when validating the plan. Plain text, shown with the
-- validated roadmap; null when there is none. Never sent to the AI, and not in the audit trail or the event.
ALTER TABLE assessment.roadmap ADD COLUMN validation_note text CHECK (char_length(validation_note) <= 1000);
