import type { components } from '@alinha/api-client'
import type { AssessmentDetail } from './api'
import { assessmentPath } from './api'
import { SECTIONS } from './questionnaire'

export type AssessmentResults = components['schemas']['AssessmentResults']
export type ControlResult = components['schemas']['ControlResult']
export type ControlStatus = components['schemas']['ControlStatus']

export const resultsPath = (assessmentId: string) => `${assessmentPath(assessmentId)}/results`
export const RESULTS_KEY = (assessmentId: string) => ['assessment', 'results', assessmentId] as const

/**
 * The NIS2 levels, lowest first. Levels are cumulative (Regulamento 756/2026 art. 30.º n.º 2): a level counts as
 * reached only when its controls and those of every level below are compliant, the same rule as the engine's
 * `currentLevel`.
 */
const LEVEL_ORDER = ['basic', 'substantial', 'high'] as const

const LEVEL_FALLBACK_LABEL: Record<string, string> = { basic: 'Básico', substantial: 'Substancial', high: 'Elevado' }

export const STATUS_LABEL: Record<ControlStatus, string> = {
  compliant: 'Cumprido',
  partial: 'Em parte',
  gap: 'Em falta',
}

export interface DomainResult {
  id: string
  name: string
  /** Highest level reached in this domain; null when not even its first level is. */
  currentLevel: string | null
  compliant: number
  total: number
  gaps: ControlResult[]
}

export interface ResultsView {
  currentLevel: string | null
  targetLevel: string
  /** 0..100, rounded. */
  coveragePercent: number
  domains: DomainResult[]
  /** Every control that is not compliant: gaps first, then partial, each in catalogue order. */
  gaps: (ControlResult & { domain: string })[]
}

const rank = (level: string) => LEVEL_ORDER.indexOf(level as (typeof LEVEL_ORDER)[number])

/** The highest level whose controls, and those of every lower level, are all compliant. */
export function levelReached(controls: Pick<ControlResult, 'level' | 'status'>[]): string | null {
  let reached: string | null = null
  for (const level of LEVEL_ORDER) {
    const atLevel = controls.filter((c) => c.level === level)
    if (atLevel.some((c) => c.status !== 'compliant')) break
    // A level the domain has no control of adds nothing, but does not stop the higher ones either.
    if (atLevel.length > 0) reached = level
  }
  return reached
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
      currentLevel: levelReached(controls),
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
    coveragePercent: Math.round(results.coverage * 100),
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

/** Whether [level] is below [target] (unknown levels are never "below"). */
export const isBelow = (level: string | null, target: string) => level === null || (rank(level) >= 0 && rank(level) < rank(target))
