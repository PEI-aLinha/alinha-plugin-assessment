import { fireEvent, screen } from '@testing-library/react'
import { describe, expect, it, vi } from 'vitest'
import { ApiError, type PluginHost } from '@alinha/plugin-sdk'
import { ACTIVE_HANDOFF_PATH, conversationPath, replyPath } from '../handoff'
import { ASSESSMENTS_PATH, type AssessmentStatus } from '../api'
import { aiSuggestionsPath } from '../aiSuggestions'
import { ASSESSMENT_ID, aiSuggestionsReady, assessmentDetail, assessmentPage, assessmentResults } from '../test/fixtures'
import { ROADMAP_PATH, validatePath } from '../roadmap'
import { REVIEW_URL, renderAt } from '../test/renderWithHost'

const OLDER_ID = '9e9e9e9e-0000-4000-8000-000000000009'

const action = { id: 'a-1', controlId: 'CTRL-A', title: 'Fazer cópias de segurança', priority: 'high', owner: 'responsible', dueOn: null, baseRank: 1, rank: 1, proposed: false, legalReferences: [], evidence: [], linkedRisks: [] }

const CONVERSATION_ID = 'c0ffee00-0000-4000-8000-000000000001'
const conversation = (extra: unknown[] = []) => ({
  id: CONVERSATION_ID, status: 'handed_off', messages: [
    { id: 'm1', role: 'user', text: 'Não percebo a medida de cópias', createdAt: '2026-12-10T10:00:00Z' },
    ...extra,
  ],
})

function fakeApi(statuses: AssessmentStatus[], actions: unknown[] = [action], handoff = false) {
  // The list is newest first; the first one has ASSESSMENT_ID, the others get other ids.
  const items = statuses.map((status, i) => assessmentDetail({ status, id: i === 0 ? ASSESSMENT_ID : `${OLDER_ID.slice(0, -1)}${i}` }))
  return vi.fn(async (path: string) => {
    if (path === ASSESSMENTS_PATH) return assessmentPage(items)
    if (path === ACTIVE_HANDOFF_PATH) return handoff ? { conversationId: CONVERSATION_ID, reason: 'requested', handedOffAt: '2026-12-10T10:00:00Z' } : undefined
    if (path === conversationPath(CONVERSATION_ID)) return conversation()
    if (path === replyPath(CONVERSATION_ID)) return conversation([{ id: 'm2', role: 'consultant', text: 'Já lhe explico', createdAt: '2026-12-10T11:00:00Z' }])
    if (path.endsWith('/ai-suggestions')) return aiSuggestionsReady
    if (path.endsWith('/results')) return assessmentResults()
    if (path === ROADMAP_PATH) {
      const id = statuses[0] === 'draft' ? `${OLDER_ID.slice(0, -1)}1` : ASSESSMENT_ID
      return { id: 'rm-1', assessmentId: id, framework: 'nis2-qnrcs', generatedAt: '2026-12-07T10:00:00Z', validated: false, actions }
    }
    const found = items.find((item) => path.endsWith(`/assessments/${item.id}`))
    if (found) return found
    if (path.endsWith('/validate')) return { id: ASSESSMENT_ID, status: 'validated' }
    throw new Error(`unexpected API call: ${path}`)
  }) as unknown as PluginHost['api'] & ReturnType<typeof vi.fn>
}

const asked = (api: ReturnType<typeof vi.fn>, wanted: string) => api.mock.calls.some(([path]) => path === wanted)

// The first render of the file also pays the cold import of the page's modules, which takes over the default 5 s
// when the whole workspace's tests run in parallel (the test itself needs ~0.2 s alone).
const FIRST_RENDER_TIMEOUT_MS = 20_000

describe('ReviewPage', () => {
  it('shows the AI suggestions of the latest evaluated assessment, skipping a newer draft', async () => {
    const api = fakeApi(['draft', 'evaluated', 'validated'])
    renderAt(REVIEW_URL, { host: { api } })

    expect(await screen.findByRole('heading', { name: 'Sugestões da IA' })).toBeInTheDocument()
    expect(await screen.findByText('Ativar autenticação multifator')).toBeInTheDocument()
    expect(screen.getAllByRole('button', { name: 'Aceitar' })).toHaveLength(3)
    expect(asked(api, aiSuggestionsPath(`${OLDER_ID.slice(0, -1)}1`))).toBe(true)
  }, FIRST_RENDER_TIMEOUT_MS)

  it('with every control met it offers validation and no AI panel', async () => {
    const api = fakeApi(['evaluated'], [])
    renderAt(REVIEW_URL, { host: { api } })

    const button = await screen.findByRole('button', { name: 'Validar avaliação e plano' })
    expect(screen.queryByRole('heading', { name: 'Sugestões da IA' })).not.toBeInTheDocument()
    expect(screen.getByRole('heading', { name: 'Respostas do cliente' })).toBeInTheDocument()
    fireEvent.click(button)
    expect(asked(api, validatePath(ASSESSMENT_ID))).toBe(false)
    fireEvent.click(await screen.findByRole('button', { name: 'Sim, validar' }))

    await vi.waitFor(() => expect(asked(api, validatePath(ASSESSMENT_ID))).toBe(true))
  })

  it('sends the trimmed message for the client with the validation, and nothing when it is blank', async () => {
    const api = fakeApi(['evaluated'], [])
    renderAt(REVIEW_URL, { host: { api } })

    fireEvent.change(await screen.findByLabelText('Mensagem para o cliente (opcional)'), { target: { value: '  Falamos na terça.  ' } })
    fireEvent.click(screen.getByRole('button', { name: 'Validar avaliação e plano' }))
    fireEvent.click(await screen.findByRole('button', { name: 'Sim, validar' }))

    await vi.waitFor(() => expect(asked(api, validatePath(ASSESSMENT_ID))).toBe(true))
    const call = api.mock.calls.find(([path]) => path === validatePath(ASSESSMENT_ID))!
    expect(JSON.parse((call[1] as { body: string }).body)).toEqual({ note: 'Falamos na terça.' })
  })

  it('sends no body when the message is blank', async () => {
    const api = fakeApi(['evaluated'], [])
    renderAt(REVIEW_URL, { host: { api } })

    fireEvent.change(await screen.findByLabelText('Mensagem para o cliente (opcional)'), { target: { value: '   ' } })
    fireEvent.click(screen.getByRole('button', { name: 'Validar avaliação e plano' }))
    fireEvent.click(await screen.findByRole('button', { name: 'Sim, validar' }))

    await vi.waitFor(() => expect(asked(api, validatePath(ASSESSMENT_ID))).toBe(true))
    const call = api.mock.calls.find(([path]) => path === validatePath(ASSESSMENT_ID))!
    expect((call[1] as { body?: string } | undefined)?.body).toBeUndefined()
  })

  it('without an evaluated one it shows the latest validated one, closed', async () => {
    renderAt(REVIEW_URL, { host: { api: fakeApi(['validated']) } })

    expect(await screen.findByText('As sugestões ficaram fechadas quando o plano foi validado.')).toBeInTheDocument()
    expect(screen.queryByRole('button', { name: 'Aceitar' })).not.toBeInTheDocument()
  })

  it('with nothing to review it says so and asks for nothing', async () => {
    const api = fakeApi(['draft', 'submitted'])
    renderAt(REVIEW_URL, { host: { api } })

    expect(await screen.findByRole('heading', { name: 'Ainda não há nada para rever' })).toBeInTheDocument()
    expect(api.mock.calls.every(([path]) => path === ASSESSMENTS_PATH)).toBe(true)
  })

  it('shows the error when the assessments cannot be read', async () => {
    const api = vi.fn(async () => { throw new ApiError(500, ASSESSMENTS_PATH) }) as unknown as PluginHost['api']
    renderAt(REVIEW_URL, { host: { api } })

    expect(await screen.findByRole('alert')).toBeInTheDocument()
  })

  it('without a handed-off conversation it says so and offers no reply box', async () => {
    renderAt(REVIEW_URL, { host: { api: fakeApi(['evaluated']) } })

    const toggle = await screen.findByRole('button', { name: /Conversa com o cliente/ })
    expect(toggle).toHaveAttribute('aria-expanded', 'false')
    fireEvent.click(toggle)
    expect(await screen.findByText(/não pediu para falar com a equipa/)).toBeInTheDocument()
    expect(screen.queryByRole('textbox', { name: 'A sua resposta ao cliente' })).not.toBeInTheDocument()
  })

  it('puts the conversation after the validation card', async () => {
    renderAt(REVIEW_URL, { host: { api: fakeApi(['evaluated'], [action], true) } })

    const validation = await screen.findByRole('heading', { name: 'Validar avaliação e plano' })
    const conversation = await screen.findByRole('button', { name: /Conversa com o cliente/ })
    expect(validation.compareDocumentPosition(conversation) & Node.DOCUMENT_POSITION_FOLLOWING).toBeTruthy()
  })

  it("shows the client's conversation and sends the consultant's reply", async () => {
    const api = fakeApi(['evaluated'], [action], true)
    renderAt(REVIEW_URL, { host: { api } })

    expect(await screen.findByText('Não percebo a medida de cópias')).toBeInTheDocument()
    expect(screen.getByText('À espera')).toBeInTheDocument()
    fireEvent.change(screen.getByRole('textbox', { name: 'A sua resposta ao cliente' }), { target: { value: 'Já lhe explico' } })
    fireEvent.click(screen.getByRole('button', { name: 'Enviar mensagem' }))

    expect(await screen.findByText('Já lhe explico', { selector: 'div' })).toBeInTheDocument()
    const call = api.mock.calls.find(([path]) => path === replyPath(CONVERSATION_ID))
    expect(JSON.parse((call?.[1] as RequestInit).body as string)).toEqual({ text: 'Já lhe explico' })
  })
})

describe('ReviewPage AI questions', () => {
  const reply = { id: 'c1', messages: [{ role: 'assistant', text: 'Resposta da IA.', sources: [], organizationSources: [], notAnswered: false, heldForReview: false, createdAt: '2026-12-14T10:00:00Z' }] }
  const withAssistant = () => {
    const base = fakeApi(['evaluated'])
    return vi.fn(async (path: string, init?: RequestInit) => {
      if (path === '/assistant/conversations' && init?.method === 'POST') return { id: 'c1', messages: [] }
      if (path === '/assistant/conversations/c1/messages') return reply
      return base(path)
    }) as unknown as PluginHost['api'] & ReturnType<typeof vi.fn>
  }

  it('sends the question clicked to the assistant', async () => {
    const api = withAssistant()
    renderAt(REVIEW_URL, { host: { api } })

    fireEvent.click(await screen.findByRole('button', { name: 'Resumir o que mudou' }))

    expect(await screen.findByText('Resposta da IA.')).toBeInTheDocument()
    const [, init] = api.mock.calls.find(([path]) => path === '/assistant/conversations/c1/messages')!
    expect(JSON.parse((init as RequestInit).body as string).text).toMatch(/o que mudou/)
  })

  it('does not offer it to someone who may not use the assistant', async () => {
    renderAt(REVIEW_URL, { host: { api: withAssistant(), can: (resource) => resource !== 'conversation' } })

    await screen.findByRole('heading', { name: 'Sugestões da IA' })
    expect(screen.queryByRole('button', { name: 'Resumir o que mudou' })).toBeNull()
  })
})
