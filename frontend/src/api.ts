import type { components } from '@alinha/api-client'

/** Types of the assessment endpoints, generated from the main repo's OpenAPI contract (`contracts/openapi`). */
type Schemas = components['schemas']

export type AnswerValue = Schemas['AnswerValue']
/** One level of the catalogue's own level scale (ADR 0015): `substantial` "Substancial", `3` "Definido". */
export type Level = Schemas['Level']
export type AssessmentStatus = Schemas['AssessmentStatus']
export type Nis2Classification = Schemas['Nis2Classification']
export type Progress = Schemas['Progress']
export type AssessmentSummary = Schemas['AssessmentSummary']
/**
 * A question as the pages use it: `version` present. The contract lists it as optional, but the server always sends
 * it (`AssessmentViews.kt`, `0` while unanswered, as#38); [checkDetail] and [checkAssigned] check it when the data
 * arrives, so nothing after that needs to.
 */
export type QuestionnaireQuestion = Omit<Schemas['QuestionnaireQuestion'], 'version'> & { version: number }
export type QuestionnaireControl = Omit<Schemas['QuestionnaireControl'], 'questions'> & { questions: QuestionnaireQuestion[] }
export type AssessmentDetail = Omit<Schemas['AssessmentDetail'], 'controls'> & { controls: QuestionnaireControl[] }
export type AssessmentPage = Schemas['AssessmentPage']
export type StartAssessmentRequest = Schemas['StartAssessmentRequest']
export type SavedAnswer = Schemas['SavedAnswer']
/**
 * One question delegated to the analyst as a task (assessment#37): `GET …/assigned-questions/{questionId}`. Nothing
 * else of the assessment (other questions, answers, progress).
 */
export type AssignedQuestion = Omit<Schemas['AssignedQuestion'], 'question'> & { question: QuestionnaireQuestion }
/** A question the Designated Officer delegated to an analyst (as#4): `GET …/delegations`. */
export type QuestionDelegation = Schemas['QuestionDelegation']
export type DelegateQuestionRequest = Schemas['DelegateQuestionRequest']
/** What the evidence providers say about a question's control (as#10). Never a control status (RNF05). */
export type QuestionVerification = Schemas['QuestionVerification']
export type QuestionEvidence = Schemas['QuestionEvidence']
/** An answer suggested from a provider's results (item 18): confirmed or ignored by the person, never applied. */
export type AnswerSuggestion = Schemas['AnswerSuggestion']

/**
 * Checks, when the data arrives, that every question has its `version`. A missing one is a server bug, not an
 * unanswered question: reading `0` would turn the next save into last-write-wins, so the query fails instead and the
 * page shows its load error, before the user does anything (as#38).
 */
export function checkDetail(detail: AssessmentDetail): AssessmentDetail {
  detail.controls.forEach((control) => control.questions.forEach(checkVersion))
  return detail
}

/** [checkDetail] for the one question delegated to an analyst. */
export function checkAssigned(assigned: AssignedQuestion): AssignedQuestion {
  checkVersion(assigned.question)
  return assigned
}

function checkVersion(question: QuestionnaireQuestion) {
  // The type says number; the check is for a server that does not keep to it.
  if (typeof question.version !== 'number') throw new Error(`The server sent no version for question ${question.id} (as#38)`)
}

/** The only framework this screen asks about for now. */
export const FRAMEWORK = 'nis2-qnrcs'
/**
 * The short checklist for organizations outside NIS2 (item 19): not an obligation, a recommendation. It flows through
 * the same assessment, results and plan as NIS2.
 */
export const ESSENTIAL_FRAMEWORK = 'essential-practices'
/** The frameworks this screen works with, NIS2 first. */
export const ASSESSMENT_FRAMEWORKS: readonly string[] = [FRAMEWORK, ESSENTIAL_FRAMEWORK]

export const ASSESSMENTS_PATH = '/assessment/assessments'
export const assessmentPath = (id: string) => `${ASSESSMENTS_PATH}/${id}`
export const answerPath = (assessmentId: string, questionId: string) =>
  `${assessmentPath(assessmentId)}/answers/${encodeURIComponent(questionId)}`
export const submitPath = (assessmentId: string) => `${assessmentPath(assessmentId)}/submit`
export const assignedQuestionPath = (assessmentId: string, questionId: string) =>
  `${assessmentPath(assessmentId)}/assigned-questions/${encodeURIComponent(questionId)}`
export const assignedAnswerPath = (assessmentId: string, questionId: string) =>
  `${assignedQuestionPath(assessmentId, questionId)}/answer`
export const delegationsPath = (assessmentId: string) => `${assessmentPath(assessmentId)}/delegations`
export const delegationPath = (assessmentId: string, questionId: string) =>
  `${delegationsPath(assessmentId)}/${encodeURIComponent(questionId)}`
/** The organization plugin's team: the analysts a question can be delegated to. */
export const MEMBERS_PATH = '/organization/members'

/** Query keys start with the plugin id, so plugins never share a cache entry. */
export const KEYS = {
  all: ['assessment'] as const,
  list: ['assessment', 'list'] as const,
  detail: (id: string) => ['assessment', 'detail', id] as const,
  assigned: (id: string, questionId: string) => ['assessment', 'assigned', id, questionId] as const,
  delegations: (id: string) => ['assessment', 'delegations', id] as const,
  members: ['assessment', 'members'] as const,
}
