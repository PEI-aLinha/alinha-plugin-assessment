import type { components } from '@alinha/api-client'
import type { AssessmentDetail } from './api'
import { assessmentPath } from './api'
import { SECTIONS } from './questionnaire'

export type AssessmentResults = components['schemas']['AssessmentResults']
export type ControlResult = components['schemas']['ControlResult']
export type ControlStatus = components['schemas']['ControlStatus']

export const resultsPath = (assessmentId: string) => `${assessmentPath(assessmentId)}/results`
export const RESULTS_KEY = (assessmentId: string) => ['assessment', 'results', assessmentId] as const

const LEVEL_FALLBACK_LABEL: Record<string, string> = { basic: 'Básico', substantial: 'Substancial', high: 'Elevado' }

/** The glossary's words (docs/ui-text.md). */
export const STATUS_LABEL: Record<ControlStatus, string> = {
  compliant: 'Cumpre',
  partial: 'Cumpre em parte',
  gap: 'Não cumpre',
}

/**
 * One area's controls, as the engine evaluated them. No level per area: that is the engine's to say, and
 * `AssessmentResults` does not carry it yet, so the page never works it out from the controls (RNF05).
 */
export interface DomainResult {
  id: string
  name: string
  compliant: number
  total: number
  gaps: ControlResult[]
}

export interface ResultsView {
  currentLevel: string | null
  targetLevel: string
  /** The engine's share of compliant controls, 0..1. */
  coverage: number
  /** Whether the engine's current level is the target: the engine evaluates up to the target, never above it. */
  meetsTarget: boolean
  domains: DomainResult[]
  /** Every control that is not compliant: gaps first, then partial, each in catalogue order. */
  gaps: (ControlResult & { domain: string })[]
}

const domainOf = (controlId: string) => SECTIONS.find((s) => controlId.startsWith(`${s.id}.`)) ?? { id: 'OTHER', name: 'Outras' }

/** Groups the engine's results by QNRCS domain, in the questionnaire's order. Decides nothing itself (RNF05). */
export function buildResults(results: AssessmentResults): ResultsView {
  const order = [...SECTIONS.map((s) => s.id), 'OTHER']
  const byDomain = new Map<string, { name: string; controls: ControlResult[] }>()
  for (const control of results.controls) {
    const domain = domainOf(control.controlId)
    const entry = byDomain.get(domain.id) ?? { name: domain.name, controls: [] }
    entry.controls.push(control)
    byDomain.set(domain.id, entry)
  }
  const domains = [...byDomain.entries()]
    .sort(([a], [b]) => order.indexOf(a) - order.indexOf(b))
    .map(([id, { name, controls }]) => ({
      id,
      name,
      compliant: controls.filter((c) => c.status === 'compliant').length,
      total: controls.length,
      gaps: controls.filter((c) => c.status !== 'compliant'),
    }))
  const severity = (s: ControlStatus) => (s === 'gap' ? 0 : 1)
  const gaps = domains
    .flatMap((d) => d.gaps.map((c) => ({ ...c, domain: d.name })))
    .map((c, index) => ({ c, index }))
    .sort((a, b) => severity(a.c.status) - severity(b.c.status) || a.index - b.index)
    .map(({ c }) => c)
  return {
    currentLevel: results.currentLevel ?? null,
    targetLevel: results.targetLevel,
    coverage: results.coverage,
    meetsTarget: results.currentLevel === results.targetLevel,
    domains,
    gaps,
  }
}

/** The label of a level id: the catalogue's own (from the assessment), else the NIS2 name. */
export function levelLabel(level: string, assessment?: Pick<AssessmentDetail, 'controls' | 'maxScaleLevel'>): string {
  const fromCatalogue = assessment?.controls.find((c) => c.scaleLevel.id === level)?.scaleLevel.label
    ?? (assessment?.maxScaleLevel.id === level ? assessment.maxScaleLevel.label : undefined)
  return fromCatalogue ?? LEVEL_FALLBACK_LABEL[level] ?? level
}
