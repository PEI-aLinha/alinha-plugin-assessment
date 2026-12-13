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

The plugin consumes `EvidenceCollected` (`internal/ProviderEvidence.kt`): `@Async @TransactionalEventListener`, then
`ProviderEvidenceRecorder`, which runs `TenantContext.runAs(event)` and its own transaction (docs/tenancy.md rule 4).
Each event is kept as one row per control in `assessment.evidence`.

- The event has no check id, and a provider gives each run new evidence ids. A tenant has one connection per provider and
  every event of a run has the same `occurredAt`, so a provider's latest run is its current state: a newer run removes
  all the provider's older rows, for every control (a control it no longer covers keeps no old result), and an event
  older than what is kept is ignored. A run with no event at all leaves the previous one in place.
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
- Evidence sets no answer and no control status (RNF05). It is a copy of what the provider stored and audited, so it is
  not audited again. Passing it to the Compliance Engine on submit (`EVIDENCE_FAILED`, `WEAK_EVIDENCE`) is a follow-up.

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

The five last ones are in `AssessmentChatActions`. The question and analyst records come from the tools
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
