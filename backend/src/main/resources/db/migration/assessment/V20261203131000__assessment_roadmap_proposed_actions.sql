-- Actions a consultant proposes on top of the planned roadmap (risk-assets#6, "Propor nova ação" in the risk
-- register): they close no catalogue control yet and have no deadline until the consultant sets one (assessment#8).
alter table assessment.roadmap_action alter column control_id drop not null;
alter table assessment.roadmap_action alter column due_on drop not null;
alter table assessment.roadmap_action add column proposed boolean not null default false;
alter table assessment.roadmap_action add constraint roadmap_action_planned_has_control
    check (proposed or (control_id is not null and due_on is not null));
