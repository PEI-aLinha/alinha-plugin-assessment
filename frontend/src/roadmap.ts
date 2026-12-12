/**
 * The current roadmap (`GET /api/assessment/roadmap`), in the rules' order. The AI's suggested order is the consultant's
 * AI suggestions (`aiSuggestions.ts`), not part of the roadmap (RF22).
 */

export const ROADMAP_PATH = '/assessment/roadmap'
export const ROADMAP_KEY = ['assessment', 'roadmap'] as const
export const validatePath = (assessmentId: string) => `/assessment/assessments/${assessmentId}/validate`

/** Longest message the consultant can leave for the client (the backend's limit). */
export const NOTE_MAX_LENGTH = 1000

/** The client's people asked before the consultant validated it (409). */
export const ROADMAP_UNDER_REVIEW = 'ROADMAP_UNDER_REVIEW'
/** No roadmap yet: the assessment was not submitted (404). */
export const ROADMAP_NOT_FOUND = 'ROADMAP_NOT_FOUND'

export interface RoadmapAction {
  id: string
  controlId: string | null
  title: string
  priority: 'high' | 'medium' | 'low'
  owner: string
  dueOn: string | null
  baseRank: number
  rank: number
  proposed: boolean
  legalReferences: string[]
  evidence: string[]
  linkedRisks: { riskId: string; level: 'high' | 'medium' | 'low'; title: string; plainLanguage?: string | null }[]
  status?: ActionStatus
  assigneeId?: string | null
}

export type ActionStatus = 'todo' | 'in-progress' | 'done'

/** The body of the follow-up (`PUT`): it replaces the three. */
export interface ActionProgress {
  status: ActionStatus
  assigneeId: string | null
  dueDate: string | null
}

export const progressPath = (actionId: string) => `${ROADMAP_PATH}/actions/${actionId}/progress`

export const STATUS_OPTIONS: { value: ActionStatus; label: string }[] = [
  { value: 'todo', label: 'Por fazer' },
  { value: 'in-progress', label: 'Em curso' },
  { value: 'done', label: 'Feito' },
]

export const OWNER_LABEL: Record<string, string> = {
  responsible: 'Responsável da organização',
  technical: 'Equipa técnica',
}

export const RISK_LEVEL_LABEL: Record<'high' | 'medium' | 'low', string> = {
  high: 'Risco alto',
  medium: 'Risco médio',
  low: 'Risco baixo',
}

export interface Roadmap {
  id: string
  assessmentId: string
  framework: string
  generatedAt: string
  validated?: boolean
  /** The consultant's message to the client, once validated. Untrusted: shown as plain text only. */
  note?: string | null
  actions: RoadmapAction[]
}

/** The actions in the order the server ranked them (`rank`), without changing the given list. */
export function inOrder(actions: readonly RoadmapAction[]): RoadmapAction[] {
  return [...actions].sort((a, b) => a.rank - b.rank)
}

export const PRIORITY_LABEL: Record<RoadmapAction['priority'], string> = {
  high: 'Prioridade alta',
  medium: 'Prioridade média',
  low: 'Prioridade baixa',
}

export const OWNER_LABEL: Record<string, string> = {
  responsible: 'Responsável pela organização',
  technical: 'Equipa técnica',
}
