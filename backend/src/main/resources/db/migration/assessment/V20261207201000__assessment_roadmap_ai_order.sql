-- RF22 (US02/US16): the AI proposes the order of the planned actions; the consultant validates it (RNF12). The
-- roadmap keeps the state of its one AI request and the draft's provenance (RNF14); each planned action keeps the AI's
-- rank and rationale. A roadmap planned before this migration has no request (ai_status null: "unavailable").
alter table assessment.roadmap add column ai_status text check (ai_status in ('PENDING', 'READY', 'FAILED'));
alter table assessment.roadmap add column ai_request_id uuid;
alter table assessment.roadmap add column ai_failure text check (char_length(ai_failure) <= 50);
alter table assessment.roadmap add column ai_model text check (char_length(ai_model) <= 200);
alter table assessment.roadmap add column ai_prompt_version text check (char_length(ai_prompt_version) <= 100);
alter table assessment.roadmap add column ai_generated_at timestamptz;
alter table assessment.roadmap add constraint roadmap_ai_ready_has_provenance
    check (ai_status is distinct from 'READY'
        or (ai_model is not null and ai_prompt_version is not null and ai_generated_at is not null));

alter table assessment.roadmap_action add column ai_rank integer check (ai_rank >= 1);
alter table assessment.roadmap_action add column ai_rationale text check (char_length(ai_rationale) <= 4000);
