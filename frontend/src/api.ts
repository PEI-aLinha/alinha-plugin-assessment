import type { components } from '@alinha/api-client'

/** Types of the assessment endpoints, generated from the main repo's OpenAPI contract (`contracts/openapi`). */
type Schemas = components['schemas']

export type AnswerValue = Schemas['AnswerValue']
export type ComplianceLevel = Schemas['ComplianceLevel']
export type AssessmentStatus = Schemas['AssessmentStatus']
export type Progress = Schemas['Progress']
export type AssessmentSummary = Schemas['AssessmentSummary']
export type QuestionnaireQuestion = Schemas['QuestionnaireQuestion']
export type QuestionnaireControl = Schemas['QuestionnaireControl']
export type AssessmentDetail = Schemas['AssessmentDetail']
export type Nis2Classification = AssessmentDetail['nis2Classification']
export type AssessmentPage = Schemas['AssessmentPage']
export type ApplicabilityInput = Schemas['ApplicabilityInput']
export type Nis2EntityType = Schemas['Nis2EntityType']
export type StartAssessmentRequest = Schemas['StartAssessmentRequest']
export type SavedAnswer = Schemas['SavedAnswer']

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
