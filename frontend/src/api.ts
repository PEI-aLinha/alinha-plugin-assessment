import type { components } from '@alinha/api-client'

/** Types of the assessment endpoints, generated from the main repo's OpenAPI contract (`contracts/openapi`). */
type Schemas = components['schemas']

/**
 * `T` with the contract's own type for `K`, made required. `K extends keyof T`: if the contract drops `K`, this stops
 * typechecking instead of quietly keeping a field the server no longer sends.
 */
type RequireKey<T, K extends keyof T> = Omit<T, K> & Required<Pick<T, K>>
/** `T` with field `K` narrowed to `V`. `K extends keyof T` for the same reason as above. */
type Narrow<T, K extends keyof T, V extends T[K]> = Omit<T, K> & { [P in K]: V }

export type AnswerValue = Schemas['AnswerValue']
/** One level of the catalogue's own level scale (ADR 0007): `substantial` "Substancial", `3` "Definido". */
export type Level = Schemas['Level']
export type AssessmentStatus = Schemas['AssessmentStatus']
export type Nis2Classification = Schemas['Nis2Classification']
export type Progress = Schemas['Progress']
export type AssessmentSummary = Schemas['AssessmentSummary']
/** The contract lists `version` as optional, but the server always sends it (`0` while unanswered, as#38). */
export type QuestionnaireQuestion = RequireKey<Schemas['QuestionnaireQuestion'], 'version'>
export type QuestionnaireControl = Narrow<Schemas['QuestionnaireControl'], 'questions', QuestionnaireQuestion[]>
export type AssessmentDetail = Narrow<Schemas['AssessmentDetail'], 'controls', QuestionnaireControl[]>
export type AssessmentPage = Schemas['AssessmentPage']
export type StartAssessmentRequest = Schemas['StartAssessmentRequest']
export type SavedAnswer = RequireKey<Schemas['SavedAnswer'], 'version'>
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
