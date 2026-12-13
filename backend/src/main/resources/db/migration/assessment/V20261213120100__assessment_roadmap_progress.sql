-- The client's follow-up of a validated plan: state, who does it and until when. The planned deadline (due_on) is the
-- rules' and stays; client_due_on is the date the organization chose instead.
alter table assessment.roadmap_action
    add column status        text not null default 'TODO' check (status in ('TODO', 'IN_PROGRESS', 'DONE')),
    -- The assignee's token sub, a member of the organization.
    add column assignee_id   text check (char_length(assignee_id) <= 255),
    add column client_due_on date;
