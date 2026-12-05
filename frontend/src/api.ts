import type { components } from '@alinha/api-client'

/** Types of the assessment endpoints, generated from the main repo's OpenAPI contract (`contracts/openapi`). */
type Schemas = components['schemas']

/** The contract lists `version` as optional, but the server always sends it (`0` while unanswered, as#38). */
type WithVersion<T> = Omit<T, 'version'> & { version: number }

export type AnswerValue = Schemas['AnswerValue']
/** One level of the catalogue's own level scale (ADR 0007): `substantial` "Substancial", `3` "Definido". */
export type Level = Schemas['Level']
export type AssessmentStatus = Schemas['AssessmentStatus']
export type Nis2Classification = Schemas['Nis2Classification']
export type Progress = Schemas['Progress']
export type AssessmentSummary = Schemas['AssessmentSummary']
export type QuestionnaireQuestion = WithVersion<Schemas['QuestionnaireQuestion']>
export type QuestionnaireControl = Omit<Schemas['QuestionnaireControl'], 'questions'> & {
  questions: QuestionnaireQuestion[]
}
export type AssessmentDetail = Omit<Schemas['AssessmentDetail'], 'controls'> & { controls: QuestionnaireControl[] }
export type AssessmentPage = Schemas['AssessmentPage']
export type StartAssessmentRequest = Schemas['StartAssessmentRequest']
export type SavedAnswer = WithVersion<Schemas['SavedAnswer']>

/** The only framework this screen asks about for now. */
export const FRAMEWORK = 'nis2-qnrcs'

export const ASSESSMENTS_PATH = '/assessment/assessments'
export const assessmentPath = (id: string) => `${ASSESSMENTS_PATH}/${id}`
export const answerPath = (assessmentId: string, questionId: string) =>
  `${assessmentPath(assessmentId)}/answers/${encodeURIComponent(questionId)}`
export const submitPath = (assessmentId: string) => `${assessmentPath(assessmentId)}/submit`

/** Query keys start with the plugin id, so plugins never share a cache entry. */
export const KEYS = {
  all: ['assessment'] as const,
  list: ['assessment', 'list'] as const,
  detail: (id: string) => ['assessment', 'detail', id] as const,
}
