-- alinha#235: the whole Evaluation of the Compliance Engine (domain levels, gaps and their reasons), as written on
-- submit, so later screens and the core's EvaluationResults can read it. Never updated (RNF05). Null for results
-- stored before this column: those are not served as a whole evaluation.
alter table assessment.result add column evaluation jsonb;
