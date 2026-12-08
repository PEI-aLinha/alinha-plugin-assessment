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
export type QuestionnaireQuestion = Schemas['QuestionnaireQuestion']
export type QuestionnaireControl = Schemas['QuestionnaireControl']
export type AssessmentDetail = Schemas['AssessmentDetail']
export type AssessmentPage = Schemas['AssessmentPage']
export type StartAssessmentRequest = Schemas['StartAssessmentRequest']
export type SavedAnswer = Schemas['SavedAnswer']
/**
 * A question's or a saved answer's `version`. The contract lists it as optional, but the server always sends it
 * (`AssessmentViews.kt`, `0` while unanswered, as#38). A missing one is a server bug, not an unanswered question, so this
 * fails instead of reading `0`, which would turn the save into last-write-wins.
 */
export function versionOf(x: { version?: number }): number {
  if (x.version === undefined) throw new Error('The server sent no version (as#38)')
  return x.version
}
/**
 * One question delegated to the analyst as a task (assessment#37): `GET …/assigned-questions/{questionId}`. Nothing
 * else of the assessment (other questions, answers, progress).
 */
export type AssignedQuestion = Schemas['AssignedQuestion']

/** The only framework this screen asks about for now. */
export const FRAMEWORK = 'nis2-qnrcs'

export const ASSESSMENTS_PATH = '/assessment/assessments'
export const assessmentPath = (id: string) => `${ASSESSMENTS_PATH}/${id}`
export const answerPath = (assessmentId: string, questionId: string) =>
  `${assessmentPath(assessmentId)}/answers/${encodeURIComponent(questionId)}`
export const submitPath = (assessmentId: string) => `${assessmentPath(assessmentId)}/submit`
export const assignedQuestionPath = (assessmentId: string, questionId: string) =>
  `${assessmentPath(assessmentId)}/assigned-questions/${encodeURIComponent(questionId)}`
export const assignedAnswerPath = (assessmentId: string, questionId: string) =>
  `${assignedQuestionPath(assessmentId, questionId)}/answer`

/** Query keys start with the plugin id, so plugins never share a cache entry. */
export const KEYS = {
  all: ['assessment'] as const,
  list: ['assessment', 'list'] as const,
  detail: (id: string) => ['assessment', 'detail', id] as const,
  assigned: (id: string, questionId: string) => ['assessment', 'assigned', id, questionId] as const,
}
