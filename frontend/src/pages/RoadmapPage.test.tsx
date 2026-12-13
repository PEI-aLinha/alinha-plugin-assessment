import { fireEvent, screen, within } from '@testing-library/react'
import { describe, expect, it, vi } from 'vitest'
import { ApiError, type PluginHost } from '@alinha/plugin-sdk'
import { MEMBERS_PATH } from '../api'
import { progressPath, ROADMAP_PATH, validatePath, type Roadmap, type RoadmapAction } from '../roadmap'
import { ROADMAP_URL, renderAt } from '../test/renderWithHost'

const ASSESSMENT = 'as-1'

function action(id: string, title: string, rank: number, overrides: Partial<RoadmapAction> = {}): RoadmapAction {
  return {
    id, controlId: id, title, priority: 'high', owner: 'responsible', dueOn: '2027-01-06', baseRank: rank, rank, proposed: false,
    legalReferences: [], evidence: [], linkedRisks: [], status: 'todo', assigneeId: null, ...overrides,
  }
}

function roadmap(overrides: Partial<Roadmap> = {}): Roadmap {
  return {
    id: 'rm-1', assessmentId: ASSESSMENT, framework: 'nis2-qnrcs', generatedAt: '2026-12-07T10:00:00Z', validated: false,
    actions: [action('CTRL-A', 'Inventariar os sistemas', 2), action('CTRL-B', 'Fazer cópias de segurança', 1)],
    ...overrides,
  }
}

function fakeApi(answer: () => unknown) {
  return vi.fn(async (path: string) => {
    if (path === ROADMAP_PATH) return answer()
    if (path === validatePath(ASSESSMENT)) return { id: ASSESSMENT, status: 'validated' }
    throw new Error(`unexpected API call: ${path}`)
  }) as unknown as PluginHost['api'] & ReturnType<typeof vi.fn>
}

const titles = () => within(screen.getByRole('list', { name: 'Ações do roadmap' })).getAllByRole('listitem').map((li) => li.textContent)

describe('RoadmapPage', () => {
  it("shows the actions in the server's order, with no AI order or label (RF22 is the consultant's AI suggestions)", async () => {
    renderAt(ROADMAP_URL, { host: { api: fakeApi(() => roadmap()) } })

    expect(await screen.findByRole('list', { name: 'Ações do roadmap' })).toBeInTheDocument()
    const items = titles()
    expect(items[0]).toContain('Fazer cópias de segurança')
    expect(items[1]).toContain('Inventariar os sistemas')
    expect(screen.queryByText(/Ordem proposta pela IA|segundo a IA|Gerado por IA|Proposta pela IA/)).toBeNull()
  })

  it('the consultant has no validate button here: they are pointed to «Revisão»', async () => {
    const api = fakeApi(() => roadmap())
    renderAt(ROADMAP_URL, { host: { api } })

    expect(await screen.findByRole('link', { name: 'Revisão' })).toBeInTheDocument()
    expect(screen.queryByRole('button', { name: 'Validar avaliação e plano' })).not.toBeInTheDocument()
    expect(api.mock.calls.some(([path]) => path === validatePath(ASSESSMENT))).toBe(false)
  })

  it('shows the owner and the due date of an action when it has them', async () => {
    const withDue = { ...action('a-1', 'Fazer cópias de segurança', 1), owner: 'technical', dueOn: '2027-01-31' }
    renderAt(ROADMAP_URL, { host: { api: fakeApi(() => roadmap({ validated: true, actions: [withDue] })), can: () => false } })

    expect(await screen.findByText('Equipa técnica')).toBeInTheDocument()
    expect(screen.getByText('31/01/2027')).toBeInTheDocument()
  })

  it('without the review permission there is no validate button', async () => {
    renderAt(ROADMAP_URL, { host: { api: fakeApi(() => roadmap()), can: (resource) => resource !== 'assessment' } })

    expect(await screen.findByRole('list', { name: 'Ações do roadmap' })).toBeInTheDocument()
    expect(screen.queryByRole('button', { name: 'Validar avaliação e plano' })).not.toBeInTheDocument()
  })

  it('shows the team message as plain text, never as markup or a link', async () => {
    const note = 'Olá <b>equipa</b>\n[clique](http://evil.example)'
    renderAt(ROADMAP_URL, { host: { api: fakeApi(() => roadmap({ validated: true, note })), can: () => false } })

    expect(await screen.findByRole('heading', { name: 'Mensagem da equipa' })).toBeInTheDocument()
    const text = screen.getByText(/Olá <b>equipa<\/b>/)
    expect(text.textContent).toBe(note)
    expect(text.querySelector('b, a')).toBeNull()
    expect(screen.queryByRole('link', { name: 'clique' })).toBeNull()
  })

  it('has no team message section when the consultant left none', async () => {
    renderAt(ROADMAP_URL, { host: { api: fakeApi(() => roadmap({ validated: true, note: null })), can: () => false } })

    await screen.findByRole('list', { name: 'Ações do roadmap' })
    expect(screen.queryByRole('heading', { name: 'Mensagem da equipa' })).toBeNull()
  })

  it('after validation the client sees the validated roadmap, without the validate button', async () => {
    renderAt(ROADMAP_URL, { host: { api: fakeApi(() => roadmap({ validated: true })), can: () => false } })

    expect(await screen.findByText('Roadmap validado pela equipa de consultoria.')).toBeInTheDocument()
    expect(titles()[0]).toContain('Fazer cópias de segurança')
    expect(screen.queryByRole('button', { name: 'Validar avaliação e plano' })).not.toBeInTheDocument()
  })

  it('before validation the client is told it is under review, with no actions', async () => {
    const underReview = () => {
      throw new ApiError(409, ROADMAP_PATH, undefined, { code: 'ROADMAP_UNDER_REVIEW', title: 'Em revisão' })
    }
    renderAt(ROADMAP_URL, { host: { api: fakeApi(underReview), can: (resource) => resource === 'conversation' } })

    expect(await screen.findByRole('heading', { name: 'Em revisão' })).toBeInTheDocument()
    expect(screen.queryByRole('list', { name: 'Ações do roadmap' })).not.toBeInTheDocument()
    expect(screen.getByRole('link', { name: 'Falar com a equipa' })).toHaveAttribute('href', '/org/comp-agueda/assistant')
  })
})

const detailed = () => roadmap({
  validated: true,
  actions: [action('CTRL-A', 'Inventariar os sistemas', 1, {
    owner: 'technical', status: 'in-progress', assigneeId: 'u-ana',
    legalReferences: ['Regulamento 756/2026, anexo I'], evidence: ['Lista de equipamentos atualizada.'],
    linkedRisks: [{ riskId: 'r1', level: 'high', title: 'Ransomware', plainLanguage: 'Ficar sem acesso aos ficheiros' }],
  })],
})

/** The roadmap, the team and the follow-up of an action, as the backend answers them. */
function followUpApi() {
  return vi.fn(async (path: string) => {
    if (path === ROADMAP_PATH) return detailed()
    if (path === MEMBERS_PATH) return [{ id: 'u1', name: 'Rui Santos', role: 'responsible' }, { id: 'u-ana', name: 'Ana Costa', role: 'analyst' }]
    if (path === '/users/names') return { names: { 'u-ana': { name: 'Ana Costa', kind: 'person' } } }
    if (path === progressPath('CTRL-A')) return detailed().actions[0]
    throw new Error(`unexpected API call: ${path}`)
  }) as unknown as PluginHost['api'] & ReturnType<typeof vi.fn>
}

const client = (resource: string, act?: string) => resource === 'roadmap' && (act === 'read' || act === 'progress')

describe('RoadmapPage, following up the plan', () => {
  it('shows who does each action, until when, what proves it, the legal basis and the linked risks', async () => {
    renderAt(ROADMAP_URL, { host: { api: followUpApi(), can: client } })

    const item = within(await screen.findByRole('list', { name: 'Ações do roadmap' })).getAllByRole('listitem')[0]
    expect(item).toHaveTextContent('Equipa técnica')
    expect(item).toHaveTextContent('06/01/2027')
    expect(item).toHaveTextContent('Em curso')
    expect(await within(item).findByText('Ana Costa')).toBeInTheDocument()
    expect(within(item).getByText('Lista de equipamentos atualizada.')).toBeInTheDocument()
    expect(within(item).getByText('Regulamento 756/2026, anexo I')).toBeInTheDocument()
    expect(item).toHaveTextContent('Ficar sem acesso aos ficheiros')
    expect(item).toHaveTextContent('Risco alto')
  })

  it('the client changes the state, the person and the date of a validated action', async () => {
    const api = followUpApi()
    renderAt(ROADMAP_URL, { host: { api, can: client } })

    fireEvent.click(await screen.findByRole('button', { name: 'Atualizar: Inventariar os sistemas' }))
    const dialog = await screen.findByRole('dialog')
    fireEvent.click(within(dialog).getByRole('radio', { name: 'Feito' }))
    fireEvent.change(within(dialog).getByLabelText(/Até quando/), { target: { value: '15/02/2027' } })
    fireEvent.click(within(dialog).getByRole('button', { name: 'Guardar' }))

    await vi.waitFor(() => {
      const call = api.mock.calls.find(([path]) => path === progressPath('CTRL-A'))
      expect(call?.[1]).toMatchObject({ method: 'PUT' })
      expect(JSON.parse((call?.[1] as RequestInit).body as string)).toEqual({ status: 'done', assigneeId: 'u-ana', dueDate: '2027-02-15' })
    })
  })

  it('without the permission, or before validation, nothing can be changed', async () => {
    renderAt(ROADMAP_URL, { host: { api: followUpApi(), can: (resource, act) => resource === 'roadmap' && act === 'read' } })

    expect(await screen.findByRole('list', { name: 'Ações do roadmap' })).toBeInTheDocument()
    expect(screen.queryByRole('button', { name: /Atualizar/ })).not.toBeInTheDocument()
  })
  it('shows the progress map once something is under way, and the rows jump-target it', async () => {
    const api = fakeApi(() => roadmap({ validated: true, actions: [action('CTRL-A', 'Inventariar', 1, { status: 'done' }), action('CTRL-B', 'Cópias', 2)] }))
    renderAt(ROADMAP_URL, { host: { api, can: () => false } })

    const map = await screen.findByRole('list', { name: 'Progresso do plano' })
    expect(within(map).getAllByRole('button')).toHaveLength(2)
    expect(document.getElementById('acao-CTRL-A')).not.toBeNull()
  })

  it('hides the map while nothing started and no deadline is close', async () => {
    const later = roadmap({ validated: true, actions: [action('CTRL-A', 'Inventariar', 1, { dueOn: null }), action('CTRL-B', 'Cópias', 2, { dueOn: '2099-01-01' })] })
    renderAt(ROADMAP_URL, { host: { api: fakeApi(() => later), can: () => false } })

    await screen.findByRole('list', { name: 'Ações do roadmap' })
    expect(screen.queryByRole('list', { name: 'Progresso do plano' })).toBeNull()
  })

  it('tells the consultant how far the risks moved an action, and not the client', async () => {
    const moved = roadmap({ actions: [action('CTRL-A', 'Inventariar', 1, { baseRank: 3 }), action('CTRL-B', 'Cópias', 2, { baseRank: 1 })] })
    const { unmount } = renderAt(ROADMAP_URL, { host: { api: fakeApi(() => moved), can: (resource, action) => resource === 'assessment' && action === 'review' } })
    expect(await screen.findByText('Subiu 2 posições: era a 3.ª')).toBeInTheDocument()
    unmount()

    renderAt(ROADMAP_URL, { host: { api: fakeApi(() => ({ ...moved, validated: true })), can: () => false } })
    await screen.findByRole('list', { name: 'Ações do roadmap' })
    expect(screen.queryByText(/Subiu/)).toBeNull()
  })
})

describe('RoadmapPage AI questions', () => {
  const reply = { id: 'c1', messages: [{ role: 'assistant', text: 'Comece pelas cópias de segurança.', sources: [], organizationSources: [], notAnswered: false, heldForReview: false, createdAt: '2026-12-14T10:00:00Z' }] }
  const apiWith = (validated: boolean) => vi.fn(async (path: string, init?: RequestInit) => {
    if (path === ROADMAP_PATH) return roadmap({ validated })
    if (path === '/assistant/conversations' && init?.method === 'POST') return { id: 'c1', messages: [] }
    if (path === '/assistant/conversations/c1/messages') return reply
    if (path === MEMBERS_PATH) return []
    throw new Error(`unexpected API call: ${path}`)
  }) as unknown as PluginHost['api'] & ReturnType<typeof vi.fn>

  it('sends the question clicked to the assistant, keeping the list of actions', async () => {
    const api = apiWith(true)
    renderAt(ROADMAP_URL, { host: { api } })

    fireEvent.click(await screen.findByRole('button', { name: 'Por onde começo?' }))

    expect(await screen.findByText('Comece pelas cópias de segurança.')).toBeInTheDocument()
    expect(screen.getByRole('list', { name: 'Ações do roadmap' })).toBeInTheDocument()
    const [, init] = api.mock.calls.find(([path]) => path === '/assistant/conversations/c1/messages')!
    expect(JSON.parse((init as RequestInit).body as string).text).toMatch(/por qual devo começar/)
  })

  it('does not offer it to someone who may not use the assistant', async () => {
    renderAt(ROADMAP_URL, { host: { api: apiWith(true), can: (resource) => resource !== 'conversation' } })

    await screen.findByRole('list', { name: 'Ações do roadmap' })
    expect(screen.queryByRole('button', { name: 'Por onde começo?' })).toBeNull()
  })

  it('does not offer it before the consultant has validated the roadmap', async () => {
    renderAt(ROADMAP_URL, { host: { api: apiWith(false) } })

    await screen.findByRole('list', { name: 'Ações do roadmap' })
    expect(screen.queryByRole('button', { name: 'Por onde começo?' })).toBeNull()
  })
})
