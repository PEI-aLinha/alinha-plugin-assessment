-- assessment#70: the evidence the Compliance Engine was given on submit, kept with the result it produced, so a later
-- provider run never changes a submitted result. [{controlId, provider, evidenceId, outcome, strength, collectedAt}];
-- null for results stored before this column.
alter table assessment.result add column evidence jsonb;

-- The live state: the engine re-run over an evaluated or validated assessment with the current evidence, one row per
-- control. The stored result stays as it is; this is what differs from it today. Written only once there is evidence.
create table assessment.control_state (
    id            uuid primary key,
    tenant_id     uuid        not null,
    assessment_id uuid        not null references assessment.assessment (id),
    control_id    text        not null check (char_length(control_id) <= 100),
    status        text        not null check (status in ('COMPLIANT', 'PARTIAL', 'GAP')),
    -- The engine's GapReason; null when compliant.
    reason        text        check (reason in ('ANSWERED_NO', 'ANSWERED_UNKNOWN', 'ANSWERED_PARTIAL',
                                                'WEAK_EVIDENCE', 'EVIDENCE_FAILED')),
    -- ["code-repository", ...]: the providers whose failed checks make the control a gap.
    providers     jsonb       not null,
    -- The client was told that evidence now fails this control (ComplianceStateChanged), until it recovers.
    announced     boolean     not null,
    -- The task to fix it was created; false while there is nobody to give it to.
    task_assigned boolean     not null,
    changed_at    timestamptz not null,
    constraint control_state_uq unique (assessment_id, control_id)
);
create index control_state_tenant_idx on assessment.control_state (tenant_id);
