-- The consultant's review conversation (item 15): the reason an assessment was returned to the client, and short
-- comments on a control or one of its questions, visible to both sides. Text is free text from people: the audit trail
-- only gets ids (AuditTrail rule), never the body.
create table assessment.review_comment (
    id            uuid primary key,
    tenant_id     uuid        not null,
    assessment_id uuid        not null references assessment.assessment (id),
    -- Null for a comment on the whole assessment (and for the reason of a return).
    control_id    text        check (char_length(control_id) <= 100),
    question_id   text        check (char_length(question_id) <= 100),
    kind          text        not null check (kind in ('COMMENT', 'RETURNED')),
    -- Which side wrote it, from the author's role at the time.
    side          text        not null check (side in ('CONSULTANT', 'CLIENT')),
    author_id     text        not null check (char_length(author_id) <= 255),
    body          text        not null check (char_length(body) between 1 and 1000),
    created_at    timestamptz not null,
    constraint review_comment_question_has_control check (question_id is null or control_id is not null)
);
create index review_comment_tenant_idx on assessment.review_comment (tenant_id);
create index review_comment_assessment_idx on assessment.review_comment (assessment_id, created_at);
