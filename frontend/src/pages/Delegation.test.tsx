import { act, fireEvent, screen, waitFor, within } from '@testing-library/react'
import { describe, expect, it, vi } from 'vitest'
import { ApiError, type PluginHost } from '@alinha/plugin-sdk'
import { assessmentPage, ASSESSMENT_ID, assessmentDetail } from '../test/fixtures'
import { ASSESSMENTS_PATH, assessmentPath, delegationPath, delegationsPath, MEMBERS_PATH, type QuestionDelegation } from '../api'
import { BASE, questionUrl, renderAt, sectionUrl } from '../test/renderWithHost'

const ANALYST = 'sub-ana'
const QUESTION = 'GR.CO-3-B-Q2'

const delegation = (overrides: Partial<QuestionDelegation> = {}): QuestionDelegation => ({
  questionId: QUESTION,
  assigneeId: ANALYST,
  dueDate: null,
  status: 'open',
  assignedAt: '2026-12-08T10:00:00Z',
  completedAt: null,
  ...overrides,
})

const members = [
  { id: 'u1', name: 'Rui Santos', email: 'rui@comp-agueda.pt', role: 'responsible' },
  { id: ANALYST, name: 'Ana Costa', email: 'ana@comp-agueda.pt', role: 'analyst' },
]

/**
 * The backend as the Designated Officer sees it: the assessment, its delegations, the team and people's names.
 * Writes are recorded in `calls` and change `delegations` like the server would.
 */
function backend({ detail = assessmentDetail(), delegations = [] as QuestionDelegation[], team = members } = {}) {
  const calls: { path: string; method: string; body?: unknown }[] = []
  let current = delegations
  const api = vi.fn(async (path: string, init?: RequestInit) => {
    const method = init?.method ?? 'GET'
    const body = init?.body ? JSON.parse(init.body as string) as Record<string, unknown> : undefined
    if (method !== 'GET' && path !== '/users/names') calls.push({ path, method, body })
    if (path === ASSESSMENTS_PATH) return assessmentPage([detail])
    if (path === assessmentPath(ASSESSMENT_ID)) return detail
    if (path === delegationsPath(ASSESSMENT_ID)) return current
    if (path === MEMBERS_PATH) return team
    if (path === '/users/names') {
      const subjects = (body?.subjects ?? []) as string[]
      return { names: Object.fromEntries(subjects.map((s) => [s, { name: team.find((m) => m.id === s)?.name ?? 'Utilizador removido', kind: 'user' }])) }
    }
    if (path === delegationPath(ASSESSMENT_ID, QUESTION) && method === 'PUT') {
      const made = delegation({ assigneeId: body?.assigneeId as string, dueDate: (body?.dueDate as string | null) ?? null })
      current = [made]
      return made
    }
    if (path === delegationPath(ASSESSMENT_ID, QUESTION) && method === 'DELETE') {
      current = []
      return undefined
    }
    throw new Error(`unexpected API call: ${method} ${path}`)
  })
  return { api: api as unknown as PluginHost['api'], calls }
}

/**
 * The button shows once the assessment, the delegations and the members have loaded: on a busy CI runner (the main
 * repo tests every workspace at once) that can take longer than the default second.
 */
const delegateButton = () => screen.findByRole('button', { name: 'Delegar a um analista' }, { timeout: 5000 })

describe('Delegating a question (assessment#4)', () => {
  it('delegates a question to an analyst of the team, with a due date', async () => {
    const { api, calls } = backend()
    renderAt(questionUrl(ASSESSMENT_ID, QUESTION), { host: { api } })

    fireEvent.click(await delegateButton())
    const dialog = await screen.findByRole('dialog', { name: 'Delegar a pergunta' })
    // Only analysts are offered: the Designated Officer answers in the questionnaire itself.
    fireEvent.click(await within(dialog).findByRole('combobox', { name: 'Analista' }))
    fireEvent.click(await screen.findByRole('option', { name: 'Ana Costa' }))
    expect(screen.queryByRole('option', { name: 'Rui Santos' })).not.toBeInTheDocument()
    fireEvent.change(within(dialog).getByLabelText(/Responder até/), { target: { value: '20/12/2030' } })
    fireEvent.click(within(dialog).getByRole('button', { name: 'Delegar' }))

    expect(await screen.findByText(/Pergunta delegada a Ana Costa/)).toBeInTheDocument()
    expect(calls).toEqual([{ path: delegationPath(ASSESSMENT_ID, QUESTION), method: 'PUT', body: { assigneeId: ANALYST, dueDate: '2030-12-20' } }])
    expect(await screen.findByText(/para responder até/)).toBeInTheDocument()
    expect(screen.getByText('Ana Costa')).toBeInTheDocument()
  })

  it('asks for an analyst before sending anything', async () => {
    const { api, calls } = backend()
    renderAt(questionUrl(ASSESSMENT_ID, QUESTION), { host: { api } })

    fireEvent.click(await delegateButton())
    const dialog = await screen.findByRole('dialog', { name: 'Delegar a pergunta' })
    await within(dialog).findByRole('combobox', { name: 'Analista' })
    fireEvent.click(within(dialog).getByRole('button', { name: 'Delegar' }))

    expect(await within(dialog).findByRole('alert')).toHaveTextContent('Escolha um analista.')
    expect(calls).toEqual([])
  })

  it('shows the server refusal on the analyst field', async () => {
    const { api: base } = backend()
    const api = vi.fn(async (path: string, init?: RequestInit) => {
      if (init?.method === 'PUT') {
        throw new ApiError(422, path, undefined, {
          code: 'VALIDATION_FAILED', errors: [{ field: 'assigneeId', message: 'Escolha um analista da sua equipa.' }],
        })
      }
      return base(path, init)
    }) as unknown as PluginHost['api']
    renderAt(questionUrl(ASSESSMENT_ID, QUESTION), { host: { api } })

    fireEvent.click(await delegateButton())
    const dialog = await screen.findByRole('dialog', { name: 'Delegar a pergunta' })
    fireEvent.click(await within(dialog).findByRole('combobox', { name: 'Analista' }))
    fireEvent.click(await screen.findByRole('option', { name: 'Ana Costa' }))
    fireEvent.click(within(dialog).getByRole('button', { name: 'Delegar' }))

    expect(await within(dialog).findByRole('alert')).toHaveTextContent('Escolha um analista da sua equipa.')
  })

  it('points to the team page when there is no analyst yet', async () => {
    const { api } = backend({ team: [members[0]] })
    renderAt(questionUrl(ASSESSMENT_ID, QUESTION), { host: { api } })

    fireEvent.click(await delegateButton())
    const dialog = await screen.findByRole('dialog', { name: 'Delegar a pergunta' })

    expect(await within(dialog).findByRole('link', { name: 'Convidar alguém na Equipa' })).toHaveAttribute('href', '/org/comp-agueda/team')
    expect(within(dialog).queryByRole('button', { name: 'Delegar' })).not.toBeInTheDocument()
  })

  it('says who has the question, and takes it back', async () => {
    const { api, calls } = backend({ delegations: [delegation()] })
    renderAt(questionUrl(ASSESSMENT_ID, QUESTION), { host: { api } })

    expect(await screen.findByText('Ana Costa')).toBeInTheDocument()
    fireEvent.click(screen.getByRole('button', { name: 'Retirar' }))

    expect(await screen.findByText('A pergunta deixou de estar delegada.')).toBeInTheDocument()
    expect(calls).toEqual([{ path: delegationPath(ASSESSMENT_ID, QUESTION), method: 'DELETE' }])
    expect(await delegateButton()).toBeInTheDocument()
  })

  it('does not offer the analyst just taken off when delegating again', async () => {
    const { api, calls } = backend({ delegations: [delegation()] })
    renderAt(questionUrl(ASSESSMENT_ID, QUESTION), { host: { api } })

    expect(await screen.findByText('Ana Costa')).toBeInTheDocument()
    fireEvent.click(screen.getByRole('button', { name: 'Retirar' }))
    fireEvent.click(await delegateButton())
    const dialog = await screen.findByRole('dialog', { name: 'Delegar a pergunta' })
    fireEvent.click(await within(dialog).findByRole('button', { name: 'Delegar' }))

    expect(await within(dialog).findByText('Escolha um analista.')).toBeInTheDocument()
    expect(calls).toEqual([{ path: delegationPath(ASSESSMENT_ID, QUESTION), method: 'DELETE' }])
  })

  it('offers no delegation once the assessment is submitted', async () => {
    const { api } = backend({ detail: assessmentDetail({ status: 'submitted' }) })
    renderAt(questionUrl(ASSESSMENT_ID, QUESTION), { host: { api } })

    await screen.findByRole('heading', { level: 1, name: /Pergunta 2 de 2/ })
    await act(async () => {})
    expect(screen.queryByRole('button', { name: 'Delegar a um analista' })).not.toBeInTheDocument()
  })

  it('offers no delegation without `assessment:delegate`', async () => {
    const { api } = backend()
    renderAt(questionUrl(ASSESSMENT_ID, QUESTION), { host: { api, can: (_r, action) => action !== 'delegate' } })

    await screen.findByRole('heading', { level: 1, name: /Pergunta 2 de 2/ })
    await act(async () => {})
    expect(screen.queryByRole('button', { name: 'Delegar a um analista' })).not.toBeInTheDocument()
    expect(vi.mocked(api).mock.calls.map(([path]) => path)).not.toContain(delegationsPath(ASSESSMENT_ID))
  })

  it("names the analyst whose answer it is, never the officer's own", async () => {
    const detail = assessmentDetail()
    detail.controls[0].questions[1] = { ...detail.controls[0].questions[1], answer: 'partial', answeredAt: '2026-12-08T11:00:00Z', version: 1, answeredBy: ANALYST }
    detail.controls[0].questions[0] = { ...detail.controls[0].questions[0], answeredBy: 'u1' }
    const { api } = backend({ detail })
    const { router } = renderAt(questionUrl(ASSESSMENT_ID, QUESTION), { host: { api } })

    expect(await screen.findByText('Resposta dada por Ana Costa.')).toBeInTheDocument()

    await act(async () => { await router.navigate(questionUrl(ASSESSMENT_ID, 'GR.CO-3-B-Q1')) })
    await screen.findByRole('heading', { level: 1, name: /Pergunta 1 de 2/ })
    expect(screen.queryByText(/Resposta dada por/)).not.toBeInTheDocument()
  })

  it('marks the question as delegated in its section, with the analyst', async () => {
    const { api } = backend({ delegations: [delegation()] })
    renderAt(sectionUrl(ASSESSMENT_ID, 'GR'), { host: { api } })

    const list = await screen.findByRole('list', { name: /Perguntas de Governação/ })
    const [, second] = within(list).getAllByRole('listitem')
    expect(await within(second).findByText('Delegada a Ana Costa')).toBeInTheDocument()
    expect(within(second).queryByText('Por responder')).not.toBeInTheDocument()
  })

  it('does not count a delegated question as "por responder" in the overview', async () => {
    const { api } = backend({ delegations: [delegation()] })
    renderAt(BASE, { host: { api } })

    expect(await screen.findByText('1 pergunta delegada ainda não tem resposta.', { exact: false })).toBeInTheDocument()
    fireEvent.click(screen.getByRole('button', { name: /Perguntas por secção/ }))
    const governance = within(screen.getByRole('list', { name: 'Secções da avaliação' })).getAllByRole('listitem')
      .find((item) => item.textContent?.includes('Governação'))!
    expect(governance).toHaveTextContent('1 delegada')
    expect(governance).not.toHaveTextContent('por responder')
    await waitFor(() => expect(governance).toHaveTextContent('1/2'))
  })
})
