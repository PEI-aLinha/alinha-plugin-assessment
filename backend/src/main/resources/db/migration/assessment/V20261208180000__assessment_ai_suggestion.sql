-- AI suggestions for a roadmap's order (FR21, FR22): a draft for the consultant, never shown to the client before
-- the roadmap is validated, and then only the items the consultant accepted. Provenance as RNF14 asks.
create table assessment.ai_suggestion (
    id             uuid primary key,
    tenant_id      uuid        not null,
    roadmap_id     uuid        not null references assessment.roadmap (id),
    model          text        not null check (char_length(model) <= 200),
    prompt_version text        not null check (char_length(prompt_version) <= 100),
    sources        jsonb       not null,
    generated_at   timestamptz not null,
    ai_generated   boolean     not null check (ai_generated),
    created_at     timestamptz not null,
    constraint ai_suggestion_roadmap_uq unique (roadmap_id)
);
create index ai_suggestion_tenant_idx on assessment.ai_suggestion (tenant_id);

create table assessment.ai_suggestion_item (
    id             uuid primary key,
    tenant_id      uuid        not null,
    suggestion_id  uuid        not null references assessment.ai_suggestion (id),
    action_id      uuid        not null references assessment.roadmap_action (id),
    suggested_rank integer     not null check (suggested_rank >= 1),
    rationale      text        not null check (char_length(rationale) between 1 and 4000),
    sources        jsonb       not null,
    decision       text        not null default 'PENDING' check (decision in ('PENDING', 'ACCEPTED', 'REJECTED')),
    decided_by     text,
    decided_at     timestamptz,
    constraint ai_suggestion_item_action_uq unique (suggestion_id, action_id),
    constraint ai_suggestion_item_rank_uq unique (suggestion_id, suggested_rank),
    constraint ai_suggestion_item_decided check ((decision = 'PENDING' and decided_by is null and decided_at is null)
                                                  or (decision <> 'PENDING' and decided_by is not null and decided_at is not null))
);
create index ai_suggestion_item_tenant_idx on assessment.ai_suggestion_item (tenant_id);
