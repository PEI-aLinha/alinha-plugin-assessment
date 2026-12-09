-- as#10: the providers' evidence (EvidenceCollected), one row per control it maps to, so the questionnaire can show a
-- question as technically verified or contradicted. A copy of what the provider stored and audited; only the latest
-- run of each provider is kept per control (older rows are removed when a newer run arrives).
create table assessment.evidence (
    id           uuid primary key,
    tenant_id    uuid        not null,
    provider     text        not null check (char_length(provider) <= 100),
    evidence_id  uuid        not null,
    control_id   text        not null check (char_length(control_id) <= 100),
    outcome      text        not null check (outcome in ('SATISFIED', 'NOT_SATISFIED')),
    strength     text        not null check (strength in ('SELF_REPORTED', 'DOCUMENT_VERIFIED', 'TECHNICALLY_VERIFIED', 'CONTINUOUSLY_VERIFIED')),
    collected_at timestamptz not null,
    -- The same event delivered twice writes nothing the second time.
    constraint evidence_uq unique (tenant_id, provider, evidence_id, control_id)
);
create index evidence_tenant_control_idx on assessment.evidence (tenant_id, control_id);
