import { fireEvent, screen, within } from '@testing-library/react'
import { describe, expect, it, vi } from 'vitest'
import type { PluginHost } from '@alinha/plugin-sdk'
import { ASSESSMENTS_PATH, assessmentPath } from '../api'
import { commentsPath, type ReviewComment } from '../review'
import { ROADMAP_PATH, type Roadmap, type RoadmapAction } from '../roadmap'
import { resultsPath } from '../results'
import { aiSuggestionsPath } from '../aiSuggestions'
import { ASSESSMENT_ID, aiSuggestionsNone, assessmentDetail, assessmentPage, assessmentResults } from '../test/fixtures'
import { BASE, RESULTS_URL, ROADMAP_URL, renderAt } from '../test/renderWithHost'

function action(id: string, title: string, rank: number, overrides: Partial<RoadmapAction> = {}): RoadmapAction {
  return {
    id, controlId: id, title, priority: 'high', owner: 'responsible', dueOn: '2099-01-06', baseRank: rank, rank, proposed: false,
    legalReferences: ['DL 125/2025, art. 27.º'], evidence: ['Registo de cópias'], linkedRisks: [{ riskId: 'r1', title: 'Risco', plainLanguage: 'Perda de dados', level: 'high' }],
    status: 'todo', assigneeId: null, ...overrides,
  }
}

const roadmap: Roadmap = {
  id: 'rm-1', assessmentId: ASSESSMENT_ID, framework: 'nis2-qnrcs', generatedAt: '2026-12-07T10:00:00Z', validated: true,
  actions: [
    action('A', 'Inventariar os sistemas', 1, { status: 'done' }),
    action('B', 'Fazer cópias de segurança', 2, { dueOn: '2020-01-01' }),
  ],
}

describe('Roadmap in the assistant pane', () => {
  const api = () => vi.fn(async (path: string) => {
    if (path === ROADMAP_PATH) return roadmap
    throw new Error(`unexpected API call: ${path}`)
  }) as unknown as PluginHost['api']

  it('shows one summary line and compact rows, with the details folded', async () => {
    renderAt(ROADMAP_URL, { host: { api: api() }, pane: true })

    expect(await screen.findByText('1 de 2 ações feitas · 1 em atraso')).toBeInTheDocument()
    expect(screen.queryByRole('heading', { name: 'Roadmap validado' })).not.toBeInTheDocument()
    expect(screen.queryByRole('list', { name: 'Progresso do plano' })).not.toBeInTheDocument()
    const rows = within(screen.getByRole('list', { name: 'Ações do roadmap' })).getAllByRole('listitem')
    expect(rows[0]).toHaveTextContent('Prazo 06/01/2099 · Atribuída a ninguém')
    const details = rows[0].querySelector('details')
    expect(details).not.toBeNull()
    expect(details).toContainElement(screen.getAllByText('DL 125/2025, art. 27.º')[0])
    expect(details).toContainElement(screen.getAllByText('Perda de dados')[0])
    expect(details?.open).toBe(false)
  })

  it('keeps the full-page layout outside the pane', async () => {
    renderAt(ROADMAP_URL, { host: { api: api() } })

    expect(await screen.findByRole('heading', { name: 'Roadmap validado' })).toBeInTheDocument()
    expect(screen.queryByText('Detalhes')).not.toBeInTheDocument()
  })
})

describe('Results in the assistant pane', () => {
  it('shows one strip of figures and folded gaps', async () => {
    const detail = assessmentDetail({ status: 'validated' })
    const api = vi.fn(async (path: string) => {
      if (path === ASSESSMENTS_PATH) return assessmentPage([detail])
      if (path === assessmentPath(ASSESSMENT_ID)) return detail
      if (path === resultsPath(ASSESSMENT_ID)) return assessmentResults()
      if (path === aiSuggestionsPath(ASSESSMENT_ID)) return aiSuggestionsNone
      return undefined
    }) as unknown as PluginHost['api']
    renderAt(RESULTS_URL, { host: { api }, pane: true })

    expect(await screen.findByText('Nível atual')).toBeInTheDocument()
    expect(screen.queryByRole('heading', { name: 'Por área' })).not.toBeInTheDocument()
    expect(screen.queryByText(/Só aparecem as áreas/)).not.toBeInTheDocument()
    const gap = screen.getByText('Autenticação multifator').closest('details')
    expect(gap).not.toBeNull()
    expect(gap?.open).toBe(false)
  })
})

describe('Assessment in the assistant pane', () => {
  const thread: ReviewComment[] = [{
    id: 'c1', authorId: 'u9', side: 'consultant', kind: 'returned', body: 'Reveja as respostas.', controlId: null, createdAt: '2026-12-11T10:00:00Z',
  } as ReviewComment]
  const api = () => vi.fn(async (path: string) => {
    if (path === ASSESSMENTS_PATH) return assessmentPage()
    if (path === assessmentPath(ASSESSMENT_ID)) return assessmentDetail()
    if (path === commentsPath(ASSESSMENT_ID)) return thread
    return []
  }) as unknown as PluginHost['api']

  it('hides the next-steps card and folds the comment form', async () => {
    renderAt(BASE, { host: { api: api() }, pane: true })

    expect(await screen.findByText('Reveja as respostas.')).toBeInTheDocument()
    expect(screen.queryByText('Depois das suas respostas')).not.toBeInTheDocument()
    const summary = screen.getByText('Escrever à equipa')
    expect(summary.closest('details')?.open).toBe(false)
    expect(screen.getByRole('link', { name: /Continuar/ })).toBeInTheDocument()
    fireEvent.click(summary)
    expect(screen.getByRole('button', { name: 'Enviar comentário' })).toBeInTheDocument()
  })

  it('shows the next-steps card on the full page', async () => {
    renderAt(BASE, { host: { api: api() } })

    expect(await screen.findByText('Depois das suas respostas')).toBeInTheDocument()
    expect(screen.queryByText('Escrever à equipa')).not.toBeInTheDocument()
  })
})
