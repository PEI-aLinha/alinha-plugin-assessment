import { fireEvent, screen, waitFor, within } from '@testing-library/react'
import { describe, expect, it, vi } from 'vitest'
import type { PluginHost } from '@alinha/plugin-sdk'
import { ASSESSMENTS_PATH } from '../api'
import { ROADMAP_PATH } from '../roadmap'
import { ASSESSMENT_ID, aiSuggestionsReady, assessmentDetail, assessmentPage, assessmentResults } from '../test/fixtures'
import { REVIEW_URL, renderAt } from '../test/renderWithHost'
import { assessmentTriagePath, roadmapTriagePath, TRIAGE_QUESTION, type Triage } from '../triage'

const finding = (code: string, subjectId: string, title: string) => ({ code, subjectId, controlId: 'CTRL-A', title })
const empty: Triage = { counts: { blocking: 0, attention: 0, ok: 4 }, blocking: [], attention: [] }
const assessmentTriage: Triage = {
  counts: { blocking: 1, attention: 1, ok: 3 },
  blocking: [finding('conflict', 'CTRL-A-Q1', 'Faz cópias de segurança?')],
  attention: [finding('unknown', 'CTRL-B-Q1', 'Tem um plano de resposta?')],
} as Triage
const roadmapTriage: Triage = {
  counts: { blocking: 0, attention: 1, ok: 2 },
  blocking: [],
  attention: [finding('no-due-date', 'a-1', 'Rever a política de acessos')],
} as Triage

const roadmap = { id: 'rm', assessmentId: ASSESSMENT_ID, framework: 'nis2-qnrcs', generatedAt: '2026-12-07T10:00:00Z', validated: false, actions: [] }

function review({ can = () => true, triage = assessmentTriage }: { can?: PluginHost['can']; triage?: Triage | 'error' } = {}) {
  const detail = assessmentDetail({ status: 'evaluated' })
  const api = vi.fn(async (path: string, init?: RequestInit) => {
    if (path === ASSESSMENTS_PATH) return assessmentPage([detail])
    if (path === assessmentTriagePath(ASSESSMENT_ID)) {
      if (triage === 'error') throw new Error('boom')
      return { assessmentId: ASSESSMENT_ID, triage }
    }
    if (path === roadmapTriagePath('nis2-qnrcs')) return { roadmapId: 'rm', assessmentId: ASSESSMENT_ID, framework: 'nis2-qnrcs', triage: roadmapTriage }
    if (path === ROADMAP_PATH) return roadmap
    if (path === '/assistant/conversations' && init?.method === 'POST') return { id: 'c1', messages: [] }
    if (path === '/assistant/conversations/c1/messages') {
      return { id: 'c1', messages: [{ role: 'assistant', text: 'Rascunho da IA.', sources: [], organizationSources: [], notAnswered: false, heldForReview: false, createdAt: '2026-12-14T10:00:00Z' }] }
    }
    if (path.endsWith('/ai-suggestions')) return aiSuggestionsReady
    if (path.endsWith('/results')) return assessmentResults()
    if (path.endsWith('/active-handoff')) return undefined
    if (path.endsWith(`/assessments/${ASSESSMENT_ID}`)) return detail
    throw new Error(`unexpected API call: ${path}`)
  }) as unknown as PluginHost['api'] & ReturnType<typeof vi.fn>
  renderAt(REVIEW_URL, { host: { api, can } })
  return api
}

describe('TriageCard', () => {
  it('shows the counts and the findings of the answers and of the plan, and who decides', async () => {
    review()

    const card = await screen.findByRole('region', { name: 'Triagem com IA' })
    expect(within(card).getByText(/A decisão é sua/)).toBeInTheDocument()
    expect(await within(card).findByText('Respondida «Sim», mas um fornecedor indica o contrário')).toBeInTheDocument()
    expect(within(card).getByText(/Faz cópias de segurança\?/)).toBeInTheDocument()
    expect(within(card).getByText('Respondida «Não sei»')).toBeInTheDocument()
    expect(await within(card).findByText('Sem prazo')).toBeInTheDocument()
    const summary = within(card).getByRole('list', { name: 'Resumo — Respostas' })
    expect(within(summary).getAllByRole('listitem').map((li) => li.textContent)).toEqual(['1 a resolver', '1 a rever', '3 sem observações'])
    expect(within(card).queryByText(/pronta para validar/i)).toBeNull()
  })

  it('says so when nothing needs a look', async () => {
    review({ triage: empty })

    expect(await screen.findByText('Nenhuma das perguntas tem observações.')).toBeInTheDocument()
  })

  it('asks the assistant the triage question only when clicked, and only who may use the assistant sees the button', async () => {
    const api = review()
    const trigger = await screen.findByRole('button', { name: 'Fazer a triagem' })
    expect(api.mock.calls.some(([p]) => p === '/assistant/conversations')).toBe(false)

    fireEvent.click(trigger)

    await waitFor(() => expect(screen.getByText('Rascunho da IA.')).toBeTruthy())
    const sent = api.mock.calls.find(([p]) => p === '/assistant/conversations/c1/messages')![1] as RequestInit
    expect(JSON.parse(sent.body as string)).toEqual({ text: TRIAGE_QUESTION })
  })

  it('has no assistant button without the conversation permission, and keeps the findings', async () => {
    review({ can: (resource) => resource !== 'conversation' })

    await screen.findByText('Respondida «Não sei»')
    expect(screen.queryByRole('button', { name: 'Fazer a triagem' })).toBeNull()
  })

  it('does not break the review when the triage cannot be calculated', async () => {
    review({ triage: 'error' })

    expect(await screen.findByText('Não foi possível calcular a triagem das respostas.')).toBeInTheDocument()
    expect(screen.getByRole('button', { name: 'Validar avaliação e plano' })).toBeInTheDocument()
  })
})
