# Assessment

**feature** plugin of [aLinha](https://github.com/PEI-aLinha/alinha). It lives in the main repo as a
submodule at `plugins/feature/assessment` and is built together with the core into a single deployable.

```
backend/    Kotlin — Spring Modulith module pt.alinha.assessment
  api/        «api» contract (the only synchronous access for other plugins)
  events/     published events
  internal/   everything else — private
  resources/db/migration/assessment/   Flyway migrations (schema assessment)
frontend/   React — @alinha/plugin-assessment (routes + menu, read by the shell)
worker/     Python — collector (providers only)
plugin.yaml manifest
```

## Development

This repo **does not build on its own**. Work inside a checkout of the main repo:

```bash
git clone --recurse-submodules git@github.com:PEI-aLinha/alinha.git
cd alinha/plugins/feature/assessment
git switch -c feat/<topic>
# ... code ...
git push -u origin feat/<topic>      # PR in this repo
```

Run the tests (from the main repo root):

```bash
./gradlew :assessment:test :app:test              # plugin tests + module verification
pnpm --filter @alinha/plugin-assessment typecheck
```

`RoadmapGoldenTest` reads the catalogues and the core's golden evaluations from the main checkout, so a change to
them there can fail the tests here.

## Rules

- Code, comments and commits in English; user-visible UI text in Portuguese.
- Backend: only use `pt.alinha.pluginapi`, the core's named interfaces (`core.tenant`, `core.access`,
  `core.audit`, `core.jobs`, `core.compliance`, `core.aigateway`) and other plugins' `api`/`events`.
- Frontend: only import `@alinha/plugin-sdk`, `@alinha/ui`, `@alinha/api-client`.
- Migrations: `V<yyyyMMddHHmmss>__<description>.sql` (the timestamp avoids collisions between plugins).
- Keep `plugin.yaml` and `*Plugin.kt` in sync (published/consumed events, permissions).

## Conversation with the client (consultant review)

On «Revisão» the last section, «Conversa com o cliente», is collapsible: open when the assistant handed a conversation
over (badge «À espera»; closed if the assessment is already validated), closed otherwise. Order of the page: results,
answers, plan, AI suggestions, validation, conversation.

- It uses `GET /assistant/conversations/active-handoff` (polled every 5 s while the tab is visible), the conversation
  itself (also 5 s) and `POST /assistant/conversations/{id}/reply`. Types come from `@alinha/api-client`.
- Typing: while the consultant writes, `POST .../typing` (at most every 3 s); `GET .../typing` is polled every 2 s and
  shows «O cliente está a escrever…». After a reply it calls `DELETE .../typing`, ignoring any failure.
- When the conversation is no longer `handed_off` the reply box is disabled with «A conversa foi devolvida ao
  assistente.». A 404, 409 or other failure of a reply gets its own plain message and keeps the text.
- The look comes from `MessageBubble` and `ChatComposer` in `@alinha/ui`. «Falar com a equipa» (client side) needs
  `conversation:write`.

## Renewal task

Validating an assessment gives the Designated Officer a task `assessment-renewal` («Refazer a avaliação <framework>»),
due 12 months after the validation (`RENEWAL_MONTHS` in `RenewalTasks.kt`, the same rule as `RENEWAL_MONTHS` in the
calendar, `plugin-sdk/src/calendar.ts`; `RenewalRuleTest` keeps them equal). Reference: the framework id, so there is
one task per framework: validating it again moves the same task to the new date (and reopens it if it was done).
Being an ordinary task, notifications' deadline reminders pick it up and the calendar shows it once. No Designated
Officer, no task. Validation never fails because of it.

## Delegated questions (analysts)

An analyst never opens the whole assessment (assessment#37). They read and answer only the questions delegated to
them, through `GET /api/assessment/assessments/{id}/assigned-questions/{questionId}` and
`PUT .../assigned-questions/{questionId}/answer` (permission `assessment:answer-assigned`).

A delegated question is a task of the organization plugin (`TaskApi`):

| Field | Value |
|---|---|
| `type` | `assessment-question` |
| `reference` | `<assessmentId>/<questionId>`, e.g. `3f6c1a52-7b0e-4d2a-9c1f-2e8b5d4a7c11/PR.GA-3-B-Q1` |
| `assigneeId` | the analyst's token `sub` |
| `link` | `assessment/<assessmentId>/questions/<questionId>` (the question page) |

The Designated Officer delegates (assessment#4, permission `assessment:delegate`):

- `GET /api/assessment/assessments/{id}/delegations`: the assessment's delegated questions, open and done.
- `PUT .../delegations/{questionId}` with `{assigneeId, dueDate?}`: creates the task (or gives it to another analyst
  and reopens it), so the analyst is notified (`TaskAssigned`). Only to an analyst of the organization
  (`TenantMembership.members()`), otherwise `422` on `assigneeId`; only while the assessment is a draft.
- `DELETE .../delegations/{questionId}`: removes the task; the analyst can no longer open the question.

The section page lets the Designated Officer pick several unanswered questions and delegate them at once: one `PUT`
per question, in order, stopping at the first failure. Each one notifies the analyst. The team page links to the
overview with `?delegate=1`, which opens the sections.

Both writes are audited on the assessment (`assessment.question.delegated` / `undelegated`) with the question and task
ids only: who got the task is in the organization plugin's own entry, and a `sub` in `details` would escape the yearly
pseudonymisation (RNF15). Each answer keeps who saved it (`answeredBy`), so the questionnaire says "Resposta dada por
{nome}" on an analyst's answer. On the overview, an unanswered question an analyst has open counts as "delegada", not
"por responder".

The task link holds the question id, which has dots (`GR.CO-3-B-Q1`): it needs the organization plugin to accept dots
inside a link segment (organization `fix(tasks)` for assessment#4).

Only an **open** task assigned to the caller opens the question; anything else is a `404` (`QUESTION_NOT_ASSIGNED`).

The save takes the same body and gives the same response as the whole-assessment one, including the `version` check
(`409 ANSWER_CHANGED`). So its response carries the assessment's `progress`: the analyst learns how many questions are
answered and how many there are, but no other question or answer. Dropping it would need a new response in the
contract, since `SavedAnswer` requires it.

The question page's route names no permission: it serves both the Designated Officer and the analyst, and a route takes
only one. The endpoints enforce the permissions.
Delegation (assessment#4) must create the tasks with exactly this type and reference (`QuestionTask` in
`internal/AssignedQuestionService.kt`).

## Provider evidence (assessment#10)

The plugin consumes `EvidenceCollected` and `EvidenceWithdrawn` (`internal/ProviderEvidence.kt`): `@Async @TransactionalEventListener`, then
`ProviderEvidenceRecorder`, which runs `TenantContext.runAs(event)` and its own transaction (docs/tenancy.md rule 4).
Each event is kept as one row per control in `assessment.evidence`.

- The event has no check id, and a provider gives each run new evidence ids. A tenant has one connection per provider and
  every event of a run has the same `occurredAt`. Of each provider and control only the newest results are kept, so an
  event arriving late is ignored for the controls that have newer ones.
- What counts (`standing` in `internal/EngineEvidence.kt`): the results of the provider's latest run, plus older
  failures of controls that run says nothing about. A check that could not be read, or a partial collection, never
  recovers a control: only a `SATISFIED` result of the same provider does. An old pass the latest run does not repeat
  counts for nothing. The other side of this: a failure of a control the provider stopped covering stays until it
  reports the control again.
- `EvidenceWithdrawn` (a provider was disconnected or deactivated, or its targets were replaced) removes that provider's
  rows and records when (`assessment.evidence_withdrawal`), so a result collected before and delivered after never counts.
- Events of one run handled at once may collide on the rows they delete: the transaction is retried (concurrency
  failure or unique violation, 3 attempts).
- The same event twice writes nothing (unique `tenant_id, provider, evidence_id, control_id`).
- Each question of the assessment's questionnaire gets `verification`: `verified` when nothing failed and at least one
  result was `TECHNICALLY_VERIFIED` or `CONTINUOUSLY_VERIFIED`, `not-satisfied` when a result failed (whatever its
  strength), and `conflict` when the answer is "yes" but a result failed. Weaker results that passed show nothing. A control that
  is not in this assessment's questionnaire (another catalogue version, above its level) is never shown.
- The event carries no catalogue version, so evidence is matched by control id alone. That holds while a control id
  keeps its meaning across catalogue versions; a new `vN/` that reuses an id for a different control would show that
  evidence on older assessments too.
- Evidence sets no answer. It is a copy of what the provider stored and audited, so it is not audited again.
- On submit, the latest run of each provider, for the questionnaire's controls, goes to the Compliance Engine
  (assessment#70) and is kept with the result (`assessment.result.evidence`), so a later run never changes it. The
  results give each control's `reason` and, for `evidence-failed`, the `evidenceProviders`.

## Live state

New evidence (and a validation) re-runs the Compliance Engine, shortly after (`alinha.assessment.live-state-delay`,
default `PT5S`, so the events of one run are evaluated together), over the latest validated assessment of each
framework and a newer one under review. The state of each control is in `assessment.control_state`; the results show
what differs from the stored result as `liveState`. The client sees it only once validated.

For a validated assessment, a control that evidence now fails, and that was not already a gap in the result:

- is published once in `ComplianceStateChanged` (`newlyFailing`; `recovered` when it passes again), ids only;
- becomes a task of the Designated Officer: type `assessment-control-fix`, reference `<framework>/<controlId>`,
  link `assessment/results`, closed when the control recovers and reopened if it fails again.

A control that fails by evidence recovers only with a pass of the same provider ("Provider evidence" above). When the
failure is withdrawn instead, it is not in `recovered`, and the fix task is taken back rather than completed. "Already a
gap in the result" stops applying once the live state has had the control as something else: fixed and broken again, it
is announced.

## Following up the plan

Once validated, the Designated Officer (`roadmap:progress`) sets each action's state (`todo`, `in-progress`, `done`),
assignee (a member of the organization) and date: `PUT /api/assessment/roadmap/actions/{actionId}/progress`. The
assignee gets a task of type `assessment-roadmap-action` (reference: the action id), closed when the action is done.
Marking that task as done in the task list closes the action; cancelling it removes the assignee. A new submission of
the framework cancels the open tasks of the earlier plans' actions, except those of proposed actions, which carry over. The state belongs to
the action: a new submission plans a new roadmap, with its actions to do (proposed actions keep theirs).

## Assistant actions (ADR 0019)

`AssessmentAssistantActions` (an `AssistantActionProvider`) lets the chat PROPOSE one operation that needs an id; the person
confirms a card and the shell calls the endpoint with their own session (permission, tenant filter and audit as for a click).

| Action id | Endpoint | Permission | Params |
|-----------|----------|------------|--------|
| `submit-assessment` | `POST /assessment/assessments/{assessmentId}/submit` | `assessment:submit` | `assessmentId` |
| `request-ai-roadmap` | `POST /assessment/assessments/{assessmentId}/ai-suggestions` | `assessment:review` | `assessmentId` |
| `save-answer` | `PUT /assessment/assessments/{assessmentId}/answers/{questionId}` | `assessment:answer` | `assessmentId`, `questionId` (entity `question`), `answer` |
| `save-assigned-answer` | `PUT /assessment/assessments/{assessmentId}/assigned-questions/{questionId}/answer` | `assessment:answer-assigned` | `assessmentId`, `questionId` (entity `assigned-question`), `answer` |
| `delegate-question` | `PUT /assessment/assessments/{assessmentId}/delegations/{questionId}` | `assessment:delegate` | `assessmentId`, `questionId`, `assigneeId` (entity `analyst`), `dueDate?` |
| `undelegate-question` | `DELETE /assessment/assessments/{assessmentId}/delegations/{questionId}` | `assessment:delegate` | `assessmentId`, `questionId` |
| `create-roadmap-action` | `POST /assessment/roadmap/actions` | `roadmap:edit` | `title`, `framework?` |
| `assign-roadmap-action` | `PUT /assessment/roadmap/actions/{actionId}/assignment` | `roadmap:assign` | `actionId` (entity `roadmap_action`), `assigneeId` (entity `analyst`), `dueDate?` |
| `update-roadmap-progress` | `PUT /assessment/roadmap/actions/{actionId}/status` | `roadmap:progress` | `actionId`, `status` (`todo`/`in-progress`/`done`) |
| `remind-roadmap-action` | `POST /assessment/roadmap/actions/{actionId}/remind` | `roadmap:assign` | `actionId` |

The eight last ones are in `AssessmentChatActions`. `update-roadmap-progress` uses `.../status`, not `.../progress`: the latter replaces state, assignee and date together, so a state-only card would clear the assignee. The roadmap action records come from `list_roadmap_actions` (validated plan only for the client; assignee by first name) and the people from `list_roadmap_assignees` (`roadmap:assign`). The question and analyst records come from the tools
`list_questionnaire` (25 per call, `section`/`status`/`offset` filters), `list_assigned_questions` /
`explain_assigned_question` and `list_assignable_analysts` (first name and role only, never the e-mail).

- The id comes from `AssessmentAssistantContext`: for a caller with `assessment:submit`, the open (DRAFT) assessment's id
  and progress. For `request-ai-roadmap`, a caller with `assessment:review` gets the id of the assessment waiting for review.
- `request-ai-roadmap` is the same call as «Pedir sugestões à IA» on «Revisão»: it only stores a draft the consultant
  accepts or rejects item by item. It needs `contracts/assistant/actions.v2.yaml` of the main repo to be loaded by the core.
- A wrong or invented id only gets a `404` (`ASSESSMENT_NOT_FOUND`), a malformed one a `400`.
- Answers are proposed by the AI and saved only when the person confirms the card (no `version` is sent); the control
  status still comes only from the Compliance Engine (RNF05). Never proposed: validating results or the roadmap (RNF12). No navigation to one assessment: the core's `navigate` takes a closed list of pages (the shared
  `open-page` already opens `assessment` and `assessment/results`).
- `AssessmentAssistantActionsTest` checks the spec against the controller's `@RequiresPermission` and mappings by reflection.

## Definition of Done

- [ ] Endpoints have `@RequiresPermission`
- [ ] Writes go to the Audit Trail in the same transaction
- [ ] Queries are filtered by `TenantContext`
- [ ] Tests pass and CI is green (including the main repo's `ModularityTest`)

## Triage for the consultant (read-only)

`GET /assessment/assessments/{id}/triage` (`assessment:review`) and `GET /assessment/roadmap/triage` (`roadmap:edit`) give the
consultant a deterministic first look (`domain/ReviewTriage`): counts of blocking / attention / ok items and at most 25
findings per list. Assessment: unanswered, «não sei», and «sim» contradicted by a provider (`verificationOf().conflict`).
Roadmap: overdue, no due date, high priority ranked behind a less urgent action, control already compliant. There is no
verdict, no «ready» flag and no validate/return action anywhere (RNF12): the decision is the consultant's click. The
tools `triage_assessment` and `triage_roadmap` give the same facts to the assistant (and, as every read tool, to the
portfolio assistant per client, ADR 0029); the review page shows them in «Triagem com IA» with the button «Fazer a triagem».
