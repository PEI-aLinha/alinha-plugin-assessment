-- When each provider last withdrew its evidence (EvidenceWithdrawn: disconnected, deactivated or its targets replaced).
-- Evidence collected up to then no longer counts, also when its event is delivered after the withdrawal.
create table assessment.evidence_withdrawal (
    id           uuid primary key,
    tenant_id    uuid        not null,
    provider     text        not null check (char_length(provider) <= 100),
    withdrawn_at timestamptz not null,
    constraint evidence_withdrawal_uq unique (tenant_id, provider)
);
