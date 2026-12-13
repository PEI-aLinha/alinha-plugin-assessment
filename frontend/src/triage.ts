import type { components } from '@alinha/api-client'
import { assessmentPath } from './api'

/** The consultant's first look at an assessment and its roadmap: deterministic findings, never a verdict (RNF05, RNF12). */
export type Triage = components['schemas']['Triage']
export type TriageFinding = components['schemas']['TriageFinding']
export type AssessmentTriage = components['schemas']['AssessmentTriage']
export type RoadmapTriage = components['schemas']['RoadmapTriage']

export const assessmentTriagePath = (assessmentId: string) => `${assessmentPath(assessmentId)}/triage`
export const roadmapTriagePath = (framework: string) => `/assessment/roadmap/triage?framework=${encodeURIComponent(framework)}`
export const ASSESSMENT_TRIAGE_KEY = (assessmentId: string) => ['assessment', 'triage', assessmentId] as const
export const ROADMAP_TRIAGE_KEY = (framework: string) => ['assessment', 'roadmap-triage', framework] as const

/** What each finding says, for the consultant. */
export const FINDING_LABEL: Record<TriageFinding['code'], string> = {
  unanswered: 'Sem resposta',
  unknown: 'Respondida «Não sei»',
  conflict: 'Respondida «Sim», mas um fornecedor indica o contrário',
  overdue: 'Prazo ultrapassado',
  'no-due-date': 'Sem prazo',
  'ranked-low': 'Prioridade alta, atrás de ações menos urgentes',
  'already-compliant': 'O controlo já está conforme',
}

/** The question the assistant is asked for the consultant's decision: it words the findings, it does not decide. */
export const TRIAGE_QUESTION =
  'Faz uma triagem desta avaliação para eu decidir se a valido ou devolvo: o que está bem, o que devo olhar e, se devolver, um rascunho da mensagem.'

/** Whether there is anything to look at. */
export const hasFindings = (triage: Triage) => triage.counts.blocking + triage.counts.attention > 0
