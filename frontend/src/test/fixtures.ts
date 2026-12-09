import type { AiSuggestions } from '../aiSuggestions'
import type { AssessmentResults } from '../results'
import type { AssessmentDetail, AssessmentPage, QuestionnaireControl, QuestionnaireQuestion } from '../api'

export const ASSESSMENT_ID = '3f6c1a52-7b0e-4d2a-9c1f-2e8b5d4a7c11'

const question = (id: string, text: string, answer: QuestionnaireQuestion['answer'] = null): QuestionnaireQuestion => ({
  id,
  text,
  explanation: `Explicação de ${id}.`,
  example: `Exemplo de ${id}.`,
  options: ['yes', 'partial', 'no', 'unknown'],
  answer,
  answeredAt: answer ? '2026-11-22T10:00:00Z' : null,
  version: answer ? 1 : 0,
})

const control = (id: string, title: string, technical: boolean, questions: QuestionnaireQuestion[]): QuestionnaireControl => ({
  id,
  title,
  level: 'basic',
  scaleLevel: { id: 'basic', label: 'Básico' },
  technical,
  questions,
})

/**
 * A small NIS2 assessment, from the real catalogue's wording: 3 sections, 5 questions, the first one answered.
 * Controls arrive out of section order (PR before ID), as nothing in the contract promises otherwise.
 */
export function assessmentDetail(overrides: Partial<AssessmentDetail> = {}): AssessmentDetail {
  return {
    id: ASSESSMENT_ID,
    framework: 'nis2-qnrcs',
    catalogueVersion: 1,
    status: 'draft',
    progress: { answered: 1, total: 5 },
    createdAt: '2026-11-22T09:00:00Z',
    updatedAt: '2026-11-22T10:00:00Z',
    catalogueTitle: 'NIS2 — Regime Jurídico da Cibersegurança',
    nis2Classification: 'important',
    nis2ClassificationOfficial: false,
    maxLevel: 'substantial',
    maxScaleLevel: { id: 'substantial', label: 'Substancial' },
    rulesVersion: '2026.11.1',
    controls: [
      control('GR.CO-3-B', 'Requisitos legais conhecidos', false, [
        question('GR.CO-3-B-Q1', 'A empresa sabe que leis e regulamentos de cibersegurança tem de cumprir?', 'yes'),
        question('GR.CO-3-B-Q2', 'Esses requisitos estão registados por escrito?'),
      ]),
      control('PR.GA-3-B', 'Autenticação multifator', true, [
        question('PR.GA-3-B-Q1', 'Os acessos remotos pedem um segundo fator, além da palavra-passe?'),
      ]),
      control('ID.GA-1-B', 'Inventário de equipamentos', false, [
        question('ID.GA-1-B-Q1', 'A empresa tem uma lista atualizada dos seus equipamentos?'),
        question('ID.GA-1-B-Q2', 'A lista diz quem é responsável por cada equipamento?'),
      ]),
    ],
    ...overrides,
  }
}

export function assessmentPage(items: AssessmentPage['items'] = [assessmentDetail()]): AssessmentPage {
  return { items, page: 0, pageSize: 20, total: items.length }
}

/**
 * The engine's results for the fixture: Governação reaches the target (substantial), Identificar has a partial
 * control and Proteger a gap, both basic, so the organization reaches no level yet.
 */
export function assessmentResults(overrides: Partial<AssessmentResults> = {}): AssessmentResults {
  return {
    assessmentId: ASSESSMENT_ID,
    evaluatedAt: '2026-11-25T10:00:00Z',
    engineVersion: 'compliance-engine/1',
    currentLevel: null,
    targetLevel: 'substantial',
    coverage: 0.5,
    controls: [
      { controlId: 'GR.CO-3-B', title: 'Requisitos legais conhecidos', level: 'basic', status: 'compliant' },
      { controlId: 'GR.PO-1-S', title: 'Política de segurança aprovada', level: 'substantial', status: 'compliant' },
      { controlId: 'ID.GA-1-B', title: 'Inventário de equipamentos', level: 'basic', status: 'partial' },
      { controlId: 'PR.GA-3-B', title: 'Autenticação multifator', level: 'basic', status: 'gap' },
    ],
    ...overrides,
  }
}

const ACTION_1 = '0b1f0000-0000-4000-8000-000000000001'
const ACTION_2 = '0b1f0000-0000-4000-8000-000000000002'
const ACTION_3 = '0b1f0000-0000-4000-8000-000000000003'

/** The AI's suggested order for the fixture, in the deterministic order of `position`; none decided yet. */
export const aiSuggestionsReady: AiSuggestions = {
  status: 'ready',
  aiGenerated: true,
  model: 'claude-test',
  promptVersion: 'roadmap-order.v1',
  sources: ['NIS2 art. 21'],
  generatedAt: '2026-12-05T10:00:00Z',
  items: [
    {
      id: '5a000000-0000-4000-8000-000000000001', actionId: ACTION_1, controlId: 'PR.GA-3-B', title: 'Ativar autenticação multifator',
      position: 1, suggestedRank: 2, rationale: 'Convém primeiro saber que equipamentos existem.', sources: ['NIS2 art. 21'],
      decision: 'pending', aiGenerated: true,
    },
    {
      id: '5a000000-0000-4000-8000-000000000002', actionId: ACTION_2, controlId: 'ID.GA-1-B', title: 'Fazer o inventário de equipamentos',
      position: 2, suggestedRank: 1, rationale: 'Sem inventário não se sabe o que proteger.', sources: [],
      decision: 'pending', aiGenerated: true,
    },
    {
      id: '5a000000-0000-4000-8000-000000000003', actionId: ACTION_3, controlId: 'GR.CO-3-B', title: 'Registar os requisitos legais',
      position: 3, suggestedRank: 3, rationale: 'Já está em curso.', sources: ['RGPD'],
      decision: 'pending', aiGenerated: true,
    },
  ],
  order: [ACTION_1, ACTION_2, ACTION_3],
}

/** The AI did not answer: the rule order stands. */
export const aiSuggestionsUnavailable: AiSuggestions = {
  status: 'unavailable', aiGenerated: false, model: null, promptVersion: null, sources: [], generatedAt: null,
  items: [], order: [ACTION_1, ACTION_2, ACTION_3],
}

/** Suggestions were never asked for. */
export const aiSuggestionsNone: AiSuggestions = { ...aiSuggestionsUnavailable, status: 'none' }

/** [aiSuggestionsReady] with the first suggestion's rationale replaced (e.g. by untrusted text). */
export function withRationale(rationale: string): AiSuggestions {
  const [first, ...rest] = aiSuggestionsReady.items
  return { ...aiSuggestionsReady, items: [{ ...first, rationale }, ...rest] }
}

/** A copy of `x` without its `version`, as a server that breaks the contract would send it (as#38). */
export function withoutVersion<T extends object>(x: T): T {
  const copy: Partial<T> & { version?: number } = { ...x }
  delete copy.version
  return copy as T
}
