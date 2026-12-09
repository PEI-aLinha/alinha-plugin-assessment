/** The current roadmap (`GET /api/assessment/roadmap`) and the AI's proposed order of it (RF22). */

export const ROADMAP_PATH = '/assessment/roadmap'
export const ROADMAP_KEY = ['assessment', 'roadmap'] as const
export const validatePath = (assessmentId: string) => `/assessment/assessments/${assessmentId}/validate`

/** The client's people asked before the consultant validated it (409). */
export const ROADMAP_UNDER_REVIEW = 'ROADMAP_UNDER_REVIEW'
/** No roadmap yet: the assessment was not submitted (404). */
export const ROADMAP_NOT_FOUND = 'ROADMAP_NOT_FOUND'

export type AiOrderStatus = 'pending' | 'ready' | 'failed' | 'unavailable'

export interface AiOrder {
  status: AiOrderStatus
  aiGenerated: boolean
  model?: string | null
  promptVersion?: string | null
  generatedAt?: string | null
}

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
  aiRank?: number | null
  aiRationale?: string | null
}

export interface Roadmap {
  id: string
  assessmentId: string
  framework: string
  generatedAt: string
  validated?: boolean
  /** Absent from a backend older than RF22: read as unavailable. */
  aiOrder?: AiOrder
  actions: RoadmapAction[]
}

/** How the page presents the order it shows. */
export type OrderNotice = 'ai' | 'ai-validated' | 'pending' | 'failed' | 'none'

/**
 * What to say about the order: the AI's (labelled, AI Act) once ready; while it is pending or failed, the catalogue's
 * with the "AI unavailable" notice (#35). A roadmap with no actions, or planned before RF22, says nothing.
 */
export function orderNotice(roadmap: Roadmap): OrderNotice {
  const status = roadmap.aiOrder?.status ?? 'unavailable'
  if (roadmap.actions.length === 0) return 'none'
  if (status === 'ready') return roadmap.validated ? 'ai-validated' : 'ai'
  if (roadmap.validated) return 'none'
  if (status === 'pending') return 'pending'
  if (status === 'failed') return 'failed'
  return 'none'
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
