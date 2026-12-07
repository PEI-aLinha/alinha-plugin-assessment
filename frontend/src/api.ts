import type { components } from '@alinha/api-client'

/** Types of the assessment endpoints, generated from the main repo's OpenAPI contract (`contracts/openapi`). */
type Schemas = components['schemas']

/**
 * `T` with field `K` narrowed to `V`, one of the contract's own types. `K extends keyof T`: if the contract drops `K`,
 * this stops typechecking instead of quietly keeping a field the server no longer sends.
 */
type Narrow<T, K extends keyof T, V extends T[K]> = Omit<T, K> & { [P in K]: V }

export type AnswerValue = Schemas['AnswerValue']
/** One level of the catalogue's own level scale (ADR 0007): `substantial` "Substancial", `3` "Definido". */
export type Level = Schemas['Level']
export type AssessmentStatus = Schemas['AssessmentStatus']
export type Nis2Classification = Schemas['Nis2Classification']
export type Progress = Schemas['Progress']
export type AssessmentSummary = Schemas['AssessmentSummary']
/**
 * `version` is optional here because the contract lists it as optional, although the server always sends it (`0` while
 * unanswered, as#38). Making it required belongs in the contract (`alinha.yaml`), not in this file.
 */
export type QuestionnaireQuestion = Schemas['QuestionnaireQuestion']
export type QuestionnaireControl = Narrow<Schemas['QuestionnaireControl'], 'questions', QuestionnaireQuestion[]>
export type AssessmentDetail = Narrow<Schemas['AssessmentDetail'], 'controls', QuestionnaireControl[]>
export type AssessmentPage = Schemas['AssessmentPage']
export type StartAssessmentRequest = Schemas['StartAssessmentRequest']
export type SavedAnswer = Schemas['SavedAnswer']
/** A question's or a saved answer's `version`: `0` when absent, which is what the server sends while unanswered. */
export const versionOf = (x: { version?: number }) => x.version ?? 0
/**
 * One question delegated to the analyst as a task (assessment#37): `GET …/assigned-questions/{questionId}`. Nothing
 * else of the assessment (other questions, answers, progress).
 */
export type AssignedQuestion = Narrow<Schemas['AssignedQuestion'], 'question', QuestionnaireQuestion>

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
