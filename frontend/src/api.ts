/**
 * Types of the assessment endpoints, as in the OpenAPI contract of PEI-aLinha/alinha#155.
 * TODO: once #155 is on the main repo's `main`, replace them with `ApiResponse<...>` / `components['schemas']`
 * from `@alinha/api-client`, like the organization plugin does.
 */

export type AnswerValue = 'yes' | 'partial' | 'no' | 'unknown'
/** One level of the catalogue's own level scale (ADR 0007): `substantial` "Substancial", `3` "Definido". */
export interface Level {
  id: string
  label: string
}
export type AssessmentStatus = 'draft' | 'submitted' | 'evaluated' | 'validated'
export type Nis2Classification = 'essential' | 'important' | 'not-covered' | 'to-be-assessed'

export interface Progress {
  answered: number
  total: number
}

export interface AssessmentSummary {
  id: string
  framework: string
  catalogueVersion: number
  status: AssessmentStatus
  progress: Progress
  createdAt: string
  updatedAt: string
}

export interface QuestionnaireQuestion {
  id: string
  text: string
  explanation: string
  example: string
  options: AnswerValue[]
  answer: AnswerValue | null
  answeredAt: string | null
  /** Version of `answer` to send back when saving it; 0 while unanswered (as#38). */
  version: number
  /** Who saved `answer` (a `sub`, named with `useUserNames`); null when unanswered or saved before as#4. */
  answeredBy?: string | null
}

export interface QuestionnaireControl {
  id: string
  title: string
  /** @deprecated the level id; use `scaleLevel`. */
  level: string
  scaleLevel: Level
  technical: boolean
  questions: QuestionnaireQuestion[]
}

export interface AssessmentDetail extends AssessmentSummary {
  catalogueTitle: string
  nis2Classification: Nis2Classification
  /** `nis2Classification` is the official CNCS qualification, not the indicative one. */
  nis2ClassificationOfficial: boolean
  /** @deprecated the level id; use `maxScaleLevel`. */
  maxLevel: string
  maxScaleLevel: Level
  rulesVersion: string
  controls: QuestionnaireControl[]
}

/**
 * One question delegated to the analyst as a task (assessment#37): `GET …/assigned-questions/{questionId}`. Nothing
 * else of the assessment (other questions, answers, progress).
 */
export interface AssignedQuestion {
  assessmentId: string
  framework: string
  catalogueTitle: string
  status: AssessmentStatus
  control: Pick<QuestionnaireControl, 'id' | 'title' | 'technical'>
  question: QuestionnaireQuestion
}

/** A question the Designated Officer delegated to an analyst (as#4): `GET …/delegations`. */
export interface QuestionDelegation {
  questionId: string
  /** The analyst's `sub`, named with `useUserNames`. */
  assigneeId: string
  dueDate: string | null
  /** `done` once the analyst marked the task as done. */
  status: 'open' | 'done'
  assignedAt: string
  completedAt: string | null
}

export interface DelegateQuestionRequest {
  assigneeId: string
  dueDate: string | null
}

export interface AssessmentPage {
  items: AssessmentSummary[]
  page: number
  pageSize: number
  total: number
}

export interface StartAssessmentRequest {
  framework: string
}

export interface SavedAnswer {
  questionId: string
  answer: AnswerValue
  answeredAt: string
  version: number
  progress: Progress
}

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
