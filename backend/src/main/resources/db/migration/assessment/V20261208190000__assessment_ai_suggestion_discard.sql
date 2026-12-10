-- The consultant may discard an AI suggestion while none of its items is accepted, to ask for a new one (FR22). A
-- discarded suggestion is kept, with who discarded it and when, and only one suggestion per roadmap is live.
alter table assessment.ai_suggestion
    add column discarded_at timestamptz,
    add column discarded_by text,
    add constraint ai_suggestion_discarded check ((discarded_at is null) = (discarded_by is null));

alter table assessment.ai_suggestion drop constraint ai_suggestion_roadmap_uq;
create unique index ai_suggestion_live_roadmap_uq on assessment.ai_suggestion (roadmap_id) where discarded_at is null;
