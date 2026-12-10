-- RF22 is the consultant's AI suggestions (ai_suggestion, ai_suggestion_item): the roadmap's own AI order, added by
-- V20261207201000, is no longer read or written. Its columns go; that migration stays as it was merged.
alter table assessment.roadmap drop constraint roadmap_ai_ready_has_provenance;
alter table assessment.roadmap
    drop column ai_status,
    drop column ai_request_id,
    drop column ai_failure,
    drop column ai_model,
    drop column ai_prompt_version,
    drop column ai_generated_at;

alter table assessment.roadmap_action
    drop column ai_rank,
    drop column ai_rationale;
