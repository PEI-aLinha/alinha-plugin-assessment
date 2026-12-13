import { fireEvent, screen, within } from '@testing-library/react'
import { describe, expect, it, vi } from 'vitest'
import { ApiError, type PluginHost } from '@alinha/plugin-sdk'
import { ASSESSMENTS_PATH, assessmentPath, type AssessmentStatus } from '../api'
import { resultsPath } from '../results'
import { aiSuggestionsPath, type AiSuggestions } from '../aiSuggestions'
import { ASSESSMENT_ID, aiSuggestionsNone, aiSuggestionsReady, assessmentDetail, assessmentPage, assessmentResults } from '../test/fixtures'
import { BASE, RESULTS_URL, renderAt } from '../test/renderWithHost'

/**
 * A fake `api` that answers by path, like the backend; [results] answers the results endpoint and [suggestions] the
 * AI suggestions (the client's view: only accepted items).
 */
function fakeApi(
  status: AssessmentStatus,
  results: () => unknown = () => assessmentResults(),
  suggestions: () => AiSuggestions = () => aiSuggestionsNone,
) {
  const detail = assessmentDetail({ status })
  return vi.fn(async (path: string) => {
    if (path === ASSESSMENTS_PATH) return assessmentPage([detail])
    if (path === assessmentPath(ASSESSMENT_ID)) return detail
    if (path === resultsPath(ASSESSMENT_ID)) return results()
    if (path === aiSuggestionsPath(ASSESSMENT_ID)) return suggestions()
    throw new Error(`unexpected API call: ${path}`)
  }) as unknown as PluginHost['api'] & ReturnType<typeof vi.fn>
}

const asked = (api: ReturnType<typeof vi.fn>, wanted: string) => api.mock.calls.some(([path]) => path === wanted)
const askedForResults = (api: ReturnType<typeof vi.fn>) => asked(api, resultsPath(ASSESSMENT_ID))
const AREAS = 'Medidas cumpridas e por cumprir em cada área'

describe('ResultsPage', () => {
  it('before submitting there are no results, and a link back to the assessment', async () => {
    const api = fakeApi('draft')
    const { router } = renderAt(RESULTS_URL, { host: { api } })

    expect(await screen.findByRole('heading', { name: 'Ainda não há resultados' })).toBeInTheDocument()
    screen.getByRole('link', { name: 'Ir para a avaliação' }).click()
    await vi.waitFor(() => expect(router.state.location.pathname).toBe(BASE))
    expect(askedForResults(api)).toBe(false)
  })

  it.each<AssessmentStatus>(['submitted', 'evaluated'])(
    'while %s and not yet validated it says it is under review, with no numbers',
    async (status) => {
      const api = fakeApi(status)
      renderAt(RESULTS_URL, { host: { api } })

      expect(await screen.findByRole('heading', { name: 'Em revisão' })).toBeInTheDocument()
      expect(screen.getByRole('link', { name: 'Falar com a equipa' })).toHaveAttribute('href', '/org/comp-agueda/assistant')
      expect(screen.queryByText(/%/)).not.toBeInTheDocument()
      expect(screen.queryByText('Nível atual')).not.toBeInTheDocument()
      expect(askedForResults(api)).toBe(false)
      expect(asked(api, assessmentPath(ASSESSMENT_ID))).toBe(false)
    },
  )

  it('shows the team message with the validated results, as plain text', async () => {
    const base = fakeApi('validated')
    const api = vi.fn(async (path: string) => path === '/assessment/roadmap'
      ? { id: 'rm-1', assessmentId: ASSESSMENT_ID, framework: 'nis2-qnrcs', generatedAt: '2026-12-07T10:00:00Z', validated: true, actions: [], note: 'Veja <i>isto</i>' }
      : base(path)) as unknown as PluginHost['api']
    renderAt(RESULTS_URL, { host: { api } })

    expect(await screen.findByRole('heading', { name: 'Mensagem da equipa' })).toBeInTheDocument()
    expect(screen.getByText('Veja <i>isto</i>')).toBeInTheDocument()
  })

  const withRoadmap = (roadmap: () => unknown) => {
    const base = fakeApi('validated')
    return vi.fn(async (path: string) => path === '/assessment/roadmap' ? roadmap() : base(path)) as unknown as PluginHost['api']
  }

  it('with no roadmap (204) it shows the results and no team message', async () => {
    renderAt(RESULTS_URL, { host: { api: withRoadmap(() => undefined) } })

    expect(await screen.findByText('Nenhum nível atingido')).toBeInTheDocument()
    expect(screen.queryByRole('heading', { name: 'Mensagem da equipa' })).not.toBeInTheDocument()
    expect(screen.queryByRole('button', { name: 'Tentar de novo' })).not.toBeInTheDocument()
  })

  it('when the roadmap fails the results still show, with nothing said about it', async () => {
    const warn = vi.spyOn(console, 'error').mockImplementation(() => undefined)
    renderAt(RESULTS_URL, { host: { api: withRoadmap(() => { throw new ApiError(500, '/assessment/roadmap') }) } })

    expect(await screen.findByText('Nenhum nível atingido')).toBeInTheDocument()
    expect(screen.queryByRole('heading', { name: 'Mensagem da equipa' })).not.toBeInTheDocument()
    expect(screen.queryByRole('button', { name: 'Tentar de novo' })).not.toBeInTheDocument()
    expect(warn).not.toHaveBeenCalled()
    warn.mockRestore()
  })

  it("does not show the note of a newer assessment's roadmap", async () => {
    const roadmap = { id: 'rm', assessmentId: 'ffffffff-0000-4000-8000-000000000001', framework: 'nis2-qnrcs', generatedAt: '2026-12-07T10:00:00Z', validated: true, actions: [], note: 'Para outra' }
    renderAt(RESULTS_URL, { host: { api: withRoadmap(() => roadmap) } })

    expect(await screen.findByText('Nenhum nível atingido')).toBeInTheDocument()
    expect(screen.queryByText('Para outra')).not.toBeInTheDocument()
  })

  it('without the right to write in conversations the review offers no link to the team', async () => {
    renderAt(RESULTS_URL, { host: { api: fakeApi('submitted'), can: () => false } })

    expect(await screen.findByRole('heading', { name: 'Em revisão' })).toBeInTheDocument()
    expect(screen.queryByRole('link', { name: 'Falar com a equipa' })).not.toBeInTheDocument()
  })

  it("after validation it shows the engine's level against the target, each area's controls, and what is missing", async () => {
    renderAt(RESULTS_URL, { host: { api: fakeApi('validated') } })

    expect(await screen.findByText('Nenhum nível atingido')).toBeInTheDocument()
    expect(screen.getByText('Ainda abaixo do nível pedido.')).toBeInTheDocument()
    expect(screen.getByText('50%')).toBeInTheDocument()

    const table = screen.getByRole('table', { name: AREAS })
    const rows = within(table).getAllByRole('row').slice(1)
    expect(rows.map((r) => within(r).getAllByRole('cell').map((c) => c.textContent?.trim()))).toEqual([
      ['Tudo cumprido', '2 de 2'],
      ['1 por cumprir', '0 de 1'],
      ['1 por cumprir', '0 de 1'],
    ])
    expect(rows.map((r) => within(r).getByRole('rowheader').textContent)).toEqual(['Governação', 'Identificar', 'Proteger'])

    const missing = within(screen.getByRole('list', { name: 'Medidas por cumprir' })).getAllByRole('listitem')
    expect(missing.map((m) => m.textContent)).toEqual([
      'Proteger · nível básicoAutenticação multifatorNão cumpre',
      'Identificar · nível básicoInventário de equipamentosCumpre em parte',
    ])
  })

  it('when every control is compliant there is nothing missing', async () => {
    const all = assessmentResults()
    const compliant = assessmentResults({
      currentLevel: 'substantial',
      coverage: 1,
      controls: all.controls.map((c) => ({ ...c, status: 'compliant' as const })),
    })
    renderAt(RESULTS_URL, { host: { api: fakeApi('validated', () => compliant) } })

    expect(await screen.findByText('Atinge o nível pedido.')).toBeInTheDocument()
    expect(screen.getByText('Todas as medidas avaliadas estão cumpridas.')).toBeInTheDocument()
  })

  it('a newer draft never hides the results already validated', async () => {
    const validated = assessmentDetail({ status: 'validated' })
    const draft = assessmentDetail({ id: 'b1c2d3e4-0000-4000-8000-000000000001', status: 'draft' })
    const api = vi.fn(async (path: string) => {
      if (path === ASSESSMENTS_PATH) return assessmentPage([draft, validated])
      if (path === assessmentPath(ASSESSMENT_ID)) return validated
      if (path === resultsPath(ASSESSMENT_ID)) return assessmentResults()
      throw new Error(`unexpected API call: ${path}`)
    }) as unknown as PluginHost['api'] & ReturnType<typeof vi.fn>
    renderAt(RESULTS_URL, { host: { api } })

    expect(await screen.findByText('Nenhum nível atingido')).toBeInTheDocument()
    expect(screen.queryByRole('heading', { name: 'Ainda não há resultados' })).not.toBeInTheDocument()
  })

  it('a newer draft never hides an older assessment still under review', async () => {
    const submitted = assessmentDetail({ status: 'submitted' })
    const draft = assessmentDetail({ id: 'b1c2d3e4-0000-4000-8000-000000000001', status: 'draft' })
    const api = vi.fn(async (path: string) => {
      if (path === ASSESSMENTS_PATH) return assessmentPage([draft, submitted])
      throw new Error(`unexpected API call: ${path}`)
    }) as unknown as PluginHost['api'] & ReturnType<typeof vi.fn>
    renderAt(RESULTS_URL, { host: { api } })

    expect(await screen.findByRole('heading', { name: 'Em revisão' })).toBeInTheDocument()
  })

  it('the results still show when the assessment detail fails, with the NIS2 level names', async () => {
    const validated = assessmentDetail({ status: 'validated' })
    const api = vi.fn(async (path: string) => {
      if (path === ASSESSMENTS_PATH) return assessmentPage([validated])
      if (path === assessmentPath(ASSESSMENT_ID)) throw new ApiError(500, path)
      if (path === resultsPath(ASSESSMENT_ID)) return assessmentResults()
      throw new Error(`unexpected API call: ${path}`)
    }) as unknown as PluginHost['api'] & ReturnType<typeof vi.fn>
    renderAt(RESULTS_URL, { host: { api } })

    expect(await screen.findByText('Nenhum nível atingido')).toBeInTheDocument()
    expect(screen.getByText('Substancial')).toBeInTheDocument()
    expect(screen.queryByRole('heading', { name: 'Não conseguimos carregar estes dados' })).not.toBeInTheDocument()
  })

  // A 5xx: since alinha#260 a 403 is a permission refusal, with its own title and no retry.
  it('a failure to load the results offers to try again', async () => {
    const api = fakeApi('validated', () => { throw new ApiError(500, resultsPath(ASSESSMENT_ID)) })
    renderAt(RESULTS_URL, { host: { api } })

    expect(await screen.findByRole('heading', { name: 'Não conseguimos carregar estes dados' })).toBeInTheDocument()
    expect(screen.getByRole('button', { name: 'Tentar de novo' })).toBeInTheDocument()
  })

  it('after validation it shows the AI suggestions the consultant accepted, labelled, in their order', async () => {
    const accepted = aiSuggestionsReady.items.slice(0, 2).map((item) => ({ ...item, decision: 'accepted' as const }))
    renderAt(RESULTS_URL, { host: { api: fakeApi('validated', undefined, () => ({ ...aiSuggestionsReady, items: accepted })) } })

    expect(await screen.findByRole('heading', { name: 'Por onde começar' })).toBeInTheDocument()
    expect(screen.getByText('Gerado por IA · aprovado pelo consultor')).toBeInTheDocument()
    const list = screen.getByRole('list', { name: 'Ações por onde começar' })
    expect(within(list).getAllByRole('listitem').map((li) => li.querySelector('p')?.textContent)).toEqual(
      accepted.map((item, index) => `${index + 1}. ${item.title}`),
    )
    expect(within(list).getByText(accepted[0].rationale)).toBeInTheDocument()
  })

  it('never labels a pending or rejected suggestion as approved, even when the server sends one (a reviewer gets them all)', async () => {
    const [first, second, third] = aiSuggestionsReady.items
    const items = [{ ...first, decision: 'rejected' as const }, { ...second, decision: 'accepted' as const }, third]
    renderAt(RESULTS_URL, { host: { api: fakeApi('validated', undefined, () => ({ ...aiSuggestionsReady, items })) } })

    const list = await screen.findByRole('list', { name: 'Ações por onde começar' })
    expect(within(list).getAllByRole('listitem').map((li) => li.querySelector('p')?.textContent)).toEqual([`1. ${second.title}`])
  })

  it('without accepted suggestions, or when they cannot be read, the results show without that section', async () => {
    renderAt(RESULTS_URL, { host: { api: fakeApi('validated') } })
    expect(await screen.findByText('Nenhum nível atingido')).toBeInTheDocument()
    expect(screen.queryByRole('heading', { name: 'Por onde começar' })).not.toBeInTheDocument()

    renderAt(RESULTS_URL, { host: { api: fakeApi('validated', undefined, () => { throw new ApiError(500, aiSuggestionsPath(ASSESSMENT_ID)) }) } })
    expect((await screen.findAllByText('Nenhum nível atingido')).length).toBeGreaterThan(0)
    expect(screen.queryByRole('heading', { name: 'Por onde começar' })).not.toBeInTheDocument()
  })

  it('before validation the AI suggestions are never asked for', async () => {
    const api = fakeApi('evaluated')
    renderAt(RESULTS_URL, { host: { api } })

    expect(await screen.findByRole('heading', { name: 'Em revisão' })).toBeInTheDocument()
    expect(asked(api, aiSuggestionsPath(ASSESSMENT_ID))).toBe(false)
  })
})

describe('ResultsPage, reasons and current state', () => {
  const withEvidence = () => {
    const results = assessmentResults()
    return assessmentResults({
      controls: results.controls.map((c) => c.status === 'gap'
        ? { ...c, reason: 'evidence-failed' as const, evidenceProviders: ['code-repository'] }
        : c.status === 'partial' ? { ...c, reason: 'answered-partial' as const, evidenceProviders: [] } : c),
      liveState: {
        controls: [{
          controlId: 'GV.OC-1-B', title: 'Contexto da organização', status: 'gap', reason: 'evidence-failed',
          evidenceProviders: ['external-surface'], changedAt: '2026-12-10T10:00:00Z',
        }],
      },
    })
  }

  it('says why each measure is missing', async () => {
    renderAt(RESULTS_URL, { host: { api: fakeApi('validated', withEvidence) } })

    const missing = within(await screen.findByRole('list', { name: 'Medidas por cumprir' })).getAllByRole('listitem')
    expect(missing[0]).toHaveTextContent('Uma verificação automática (repositório de código) encontrou um problema.')
    expect(missing[1]).toHaveTextContent('Respondeu «Em parte».')
  })

  it('shows what today differs from the validated result, with the cause', async () => {
    renderAt(RESULTS_URL, { host: { api: fakeApi('validated', withEvidence) } })

    const current = within(await screen.findByRole('list', { name: 'Alterações desde a avaliação' })).getAllByRole('listitem')
    expect(current).toHaveLength(1)
    expect(current[0]).toHaveTextContent('Contexto da organização')
    expect(current[0]).toHaveTextContent('Não cumpre')
    expect(current[0]).toHaveTextContent('análise do site e domínio')
    expect(current[0]).toHaveTextContent('10/12/2026')
    expect(screen.getByRole('heading', { name: 'Estado atual' })).toBeInTheDocument()
  })

  it('shows no current state when nothing differs', async () => {
    renderAt(RESULTS_URL, { host: { api: fakeApi('validated') } })

    expect(await screen.findByRole('list', { name: 'Medidas por cumprir' })).toBeInTheDocument()
    expect(screen.queryByRole('heading', { name: 'Estado atual' })).not.toBeInTheDocument()
  })
})

describe('ResultsPage AI questions', () => {
  const reply = { id: 'c1', messages: [{ role: 'assistant', text: 'Faltam medidas na área das pessoas.', sources: [], organizationSources: [], notAnswered: false, heldForReview: false, createdAt: '2026-12-14T10:00:00Z' }] }
  const withAssistant = () => {
    const base = fakeApi('validated')
    return vi.fn(async (path: string, init?: RequestInit) => {
      if (path === '/assistant/conversations' && init?.method === 'POST') return { id: 'c1', messages: [] }
      if (path === '/assistant/conversations/c1/messages') return reply
      return base(path)
    }) as unknown as PluginHost['api'] & ReturnType<typeof vi.fn>
  }

  it('sends the question clicked to the assistant', async () => {
    const api = withAssistant()
    renderAt(RESULTS_URL, { host: { api } })

    fireEvent.click(await screen.findByRole('button', { name: 'O que falta mais?' }))

    expect(await screen.findByText('Faltam medidas na área das pessoas.')).toBeInTheDocument()
    const [, init] = api.mock.calls.find(([path]) => path === '/assistant/conversations/c1/messages')!
    expect(JSON.parse((init as RequestInit).body as string).text).toMatch(/mais medidas por cumprir/)
  })

  it('does not offer it to someone who may not use the assistant', async () => {
    renderAt(RESULTS_URL, { host: { api: withAssistant(), can: (resource) => resource !== 'conversation' } })

    await screen.findByText('Nível atual')
    expect(screen.queryByRole('button', { name: 'O que falta mais?' })).toBeNull()
  })

  it('does not offer it while the results are under review', async () => {
    renderAt(RESULTS_URL, { host: { api: fakeApi('submitted') } })

    await screen.findByRole('heading', { name: 'Em revisão' })
    expect(screen.queryByRole('button', { name: 'O que falta mais?' })).toBeNull()
  })
})
