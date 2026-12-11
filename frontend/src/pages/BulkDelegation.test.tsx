import { act, fireEvent, screen, waitFor, within } from '@testing-library/react'
import { describe, expect, it, vi } from 'vitest'
import { ApiError, type PluginHost } from '@alinha/plugin-sdk'
import { ASSESSMENT_ID, assessmentDetail } from '../test/fixtures'
import { assessmentPath, delegationPath, delegationsPath, MEMBERS_PATH, type QuestionDelegation } from '../api'
import { renderAt, sectionUrl } from '../test/renderWithHost'

const ANALYST = 'sub-ana'
const FIRST = 'ID.GA-1-B-Q1'
const SECOND = 'ID.GA-1-B-Q2'

const members = [
  { id: 'u1', name: 'Rui Santos', email: 'rui@comp-agueda.pt', role: 'responsible' },
  { id: ANALYST, name: 'Ana Costa', email: 'ana@comp-agueda.pt', role: 'analyst' },
]

const delegation = (questionId: string): QuestionDelegation =>
  ({ questionId, assigneeId: ANALYST, dueDate: null, status: 'open', assignedAt: '2026-12-08T10:00:00Z', completedAt: null })

/** The backend as the Designated Officer sees it. `failing` holds question ids whose delegation is refused. */
function backend({ detail = assessmentDetail(), team = members, delegated = [] as string[], failing = new Set<string>() } = {}) {
  const puts: { path: string; body: unknown }[] = []
  let current = delegated.map(delegation)
  let delegationReads = 0
  const api = vi.fn(async (path: string, init?: RequestInit) => {
    if (init?.method === 'PUT') {
      puts.push({ path, body: JSON.parse(init.body as string) })
      const questionId = decodeURIComponent(path.slice(delegationsPath(ASSESSMENT_ID).length + 1))
      if (failing.has(questionId)) throw new ApiError(500, path)
      current = [...current.filter((d) => d.questionId !== questionId), delegation(questionId)]
      return delegation(questionId)
    }
    if (path === assessmentPath(ASSESSMENT_ID)) return detail
    if (path === delegationsPath(ASSESSMENT_ID)) { delegationReads += 1; return current }
    if (path === MEMBERS_PATH) return team
    if (path === '/users/names') return { names: { [ANALYST]: { name: 'Ana Costa', kind: 'user' } } }
    throw new Error(`unexpected API call: ${init?.method ?? 'GET'} ${path}`)
  })
  return { api: api as unknown as PluginHost['api'], puts, reads: () => delegationReads }
}

const render = (api: PluginHost['api'], host: Partial<PluginHost> = {}, section = 'ID') =>
  renderAt(sectionUrl(ASSESSMENT_ID, section), { host: { api, ...host } })

const checkbox = (n: number) => screen.findByRole('checkbox', { name: new RegExp(`^Selecionar a pergunta ${n}:`) }, { timeout: 5000 })
const bulkButton = () => screen.getByRole('button', { name: 'Delegar selecionadas' })

async function chooseAna(count: number) {
  fireEvent.click(bulkButton())
  const dialog = await screen.findByRole('dialog', { name: count === 1 ? 'Delegar 1 pergunta' : `Delegar ${count} perguntas` })
  fireEvent.click(await within(dialog).findByRole('combobox', { name: 'Analista' }))
  fireEvent.click(await screen.findByRole('option', { name: 'Ana Costa' }))
  return dialog
}

const selectAll = async () => {
  await checkbox(1)
  fireEvent.click(screen.getByRole('button', { name: 'Selecionar todas' }))
}

describe('Delegating several questions at once', () => {
  it('delegates the selected questions in order and reads the delegations again once', async () => {
    const { api, puts, reads } = backend()
    render(api)
    fireEvent.click(await checkbox(2))
    fireEvent.click(await checkbox(1))
    expect(screen.getByText('2 perguntas selecionadas')).toHaveAttribute('role', 'status')
    const before = reads()

    const dialog = await chooseAna(2)
    fireEvent.change(within(dialog).getByLabelText(/Responder até/), { target: { value: '20/12/2030' } })
    fireEvent.click(within(dialog).getByRole('button', { name: 'Delegar' }))

    expect(await screen.findByText('2 perguntas delegadas a Ana Costa.', { exact: false })).toBeInTheDocument()
    expect(puts).toEqual([FIRST, SECOND].map((id) => ({
      path: delegationPath(ASSESSMENT_ID, id), body: { assigneeId: ANALYST, dueDate: '2030-12-20' },
    })))
    expect(reads()).toBe(before + 1)
    expect(await screen.findAllByText('Delegada a Ana Costa')).toHaveLength(2)
    expect(screen.getByText('Nenhuma pergunta selecionada')).toHaveAttribute('role', 'status')
    await waitFor(() => expect(screen.getByRole('link', { name: /lista atualizada/ })).toHaveFocus())
  })

  it('stops at the first failure, keeps what is left selected and sends only that on retry', async () => {
    const failing = new Set([SECOND])
    const { api, puts } = backend({ failing })
    render(api)
    await selectAll()
    const dialog = await chooseAna(2)
    fireEvent.click(within(dialog).getByRole('button', { name: 'Delegar' }))

    expect(await within(dialog).findByRole('alert')).toHaveTextContent('1 de 2 perguntas delegadas.')
    expect(puts).toHaveLength(2)

    failing.clear()
    fireEvent.click(await within(dialog).findByRole('button', { name: 'Delegar' }))

    expect(await screen.findByText('1 pergunta delegada a Ana Costa.', { exact: false })).toBeInTheDocument()
    expect(puts.map((p) => p.path)).toEqual([FIRST, SECOND, SECOND].map((id) => delegationPath(ASSESSMENT_ID, id)))
  })

  it('warns that already delegated questions change hands', async () => {
    const { api } = backend({ delegated: [FIRST] })
    render(api)
    await selectAll()

    const dialog = await chooseAna(2)

    expect(within(dialog).getByText(/1 pergunta já está delegada/)).toBeInTheDocument()
  })

  it('asks for an analyst before sending anything', async () => {
    const { api, puts } = backend()
    render(api)
    await selectAll()
    fireEvent.click(bulkButton())
    const dialog = await screen.findByRole('dialog', { name: 'Delegar 2 perguntas' })
    await within(dialog).findByRole('combobox', { name: 'Analista' })

    fireEvent.click(within(dialog).getByRole('button', { name: 'Delegar' }))

    expect(await within(dialog).findByText('Escolha um analista.')).toBeInTheDocument()
    expect(puts).toEqual([])
  })

  it('keeps the button off until something is selected', async () => {
    render(backend().api)
    await checkbox(1)

    expect(bulkButton()).toBeDisabled()
  })

  it('points to the team page when there is no analyst yet', async () => {
    render(backend({ team: [members[0]] }).api)
    await selectAll()
    fireEvent.click(bulkButton())

    expect(await screen.findByRole('link', { name: 'Convidar alguém na Equipa' })).toHaveAttribute('href', '/org/comp-agueda/team')
  })

  it('offers no checkbox for an answered question', async () => {
    render(backend().api, {}, 'GR')

    expect(await checkbox(2)).toBeInTheDocument()
    expect(screen.queryByRole('checkbox', { name: /^Selecionar a pergunta 1:/ })).not.toBeInTheDocument()
  })

  it.each([
    ['without `assessment:delegate`', assessmentDetail(), { can: (_r: string, action?: string) => action !== 'delegate' }],
    ['once the assessment is submitted', assessmentDetail({ status: 'submitted' }), {}],
  ])('offers no selection %s', async (_case, detail, host) => {
    render(backend({ detail }).api, host)

    await screen.findByRole('list', { name: /Perguntas de/ })
    await act(async () => {})
    expect(screen.queryByRole('checkbox')).not.toBeInTheDocument()
    expect(screen.queryByRole('button', { name: 'Delegar selecionadas' })).not.toBeInTheDocument()
  })

  it('says it cannot select when the delegations do not load', async () => {
    const { api: base } = backend()
    const api = vi.fn(async (path: string, init?: RequestInit) => {
      if (path === delegationsPath(ASSESSMENT_ID)) throw new ApiError(500, path)
      return base(path, init)
    }) as unknown as PluginHost['api']
    render(api)

    expect(await screen.findByText(/Não é possível delegar várias perguntas agora/)).toBeInTheDocument()
    expect(screen.queryByRole('checkbox')).not.toBeInTheDocument()
  })

  it('keeps the dialog and its count when reading again fails too, as when the connection drops', async () => {
    const { api: base } = backend({ failing: new Set([SECOND]) })
    let offline = false
    const api = vi.fn(async (path: string, init?: RequestInit) => {
      if (offline) throw new ApiError(500, path)
      if (path === delegationPath(ASSESSMENT_ID, SECOND)) offline = true
      return base(path, init)
    }) as unknown as PluginHost['api']
    render(api)
    await selectAll()
    const dialog = await chooseAna(2)

    fireEvent.click(within(dialog).getByRole('button', { name: 'Delegar' }))

    expect(await within(dialog).findByRole('alert')).toHaveTextContent('1 de 2 perguntas delegadas.')
    expect(screen.queryByText(/Não é possível delegar várias perguntas agora/)).not.toBeInTheDocument()
  })

  it('says why nothing went when the assessment was submitted meanwhile', async () => {
    const detail = assessmentDetail()
    const { api: base } = backend({ detail })
    let submitted = false
    const api = vi.fn(async (path: string, init?: RequestInit) => {
      if (init?.method === 'PUT') {
        submitted = true
        throw new ApiError(409, path)
      }
      if (submitted && path === assessmentPath(ASSESSMENT_ID)) return { ...detail, status: 'submitted' }
      return base(path, init)
    }) as unknown as PluginHost['api']
    render(api)
    await selectAll()
    const dialog = await chooseAna(2)

    fireEvent.click(within(dialog).getByRole('button', { name: 'Delegar' }))

    expect(await within(dialog).findByRole('alert')).toHaveTextContent('0 de 2 perguntas delegadas.')
    await waitFor(() => expect(screen.queryByRole('checkbox', { hidden: true })).not.toBeInTheDocument())
    expect(within(dialog).queryByRole('button', { name: 'Delegar' })).not.toBeInTheDocument()
  })

})
