import { act, fireEvent, render, screen } from '@testing-library/react'
import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { ApiError, PluginHostContext, type PluginHost } from '@alinha/plugin-sdk'
import { ACTIVE_HANDOFF_PATH, conversationPath, replyPath, typingPath } from '../handoff'
import { ClientConversation } from './ClientConversation'

const ID = 'c0ffee00-0000-4000-8000-000000000001'
const handoff = { conversationId: ID, reason: 'requested', handedOffAt: '2026-12-10T10:00:00Z' }
const msg = (id: string, role: string, text: string) => ({ id, role, text, createdAt: '2026-12-10T10:00:00Z' })

interface State {
  active: unknown
  activeError?: Error
  conversation: { id: string; status: string; messages: unknown[] }
  typing: string[]
  replyError?: Error
}

function setup(initial: Partial<State> = {}, props: { validated?: boolean } = {}) {
  const state: State = {
    active: handoff,
    conversation: { id: ID, status: 'handed_off', messages: [msg('m1', 'user', 'Não percebo a medida')] },
    typing: [],
    ...initial,
  }
  const api = vi.fn(async (path: string, init?: RequestInit) => {
    if (path === ACTIVE_HANDOFF_PATH) {
      if (state.activeError) throw state.activeError
      return state.active
    }
    if (path === typingPath(ID)) return init?.method ? undefined : { typing: state.typing }
    if (path === replyPath(ID)) {
      if (state.replyError) throw state.replyError
      return { ...state.conversation, messages: [...state.conversation.messages, msg('m9', 'consultant', 'Já lhe explico')] }
    }
    if (path === conversationPath(ID)) return state.conversation
    throw new Error(`unexpected API call: ${path}`)
  }) as unknown as PluginHost['api'] & ReturnType<typeof vi.fn>
  const host = {
    tenantId: 't1',
    organization: { id: 't1', slug: 'x', name: 'X' },
    user: { id: 'u', name: 'U', roles: ['consultant'] },
    can: () => true,
    api,
    reauthenticate: vi.fn(),
  } as PluginHost
  const queryClient = new QueryClient({ defaultOptions: { queries: { retry: false }, mutations: { retry: false } } })
  render(
    <QueryClientProvider client={queryClient}>
      <PluginHostContext.Provider value={host}><ClientConversation {...props} /></PluginHostContext.Provider>
    </QueryClientProvider>,
  )
  return { api, state }
}

const calls = (api: ReturnType<typeof vi.fn>, path: string, method?: string) =>
  api.mock.calls.filter(([p, init]) => p === path && (init as RequestInit | undefined)?.method === method).length
const toggle = () => screen.getByRole('button', { name: /Conversa com o cliente/ })
// Advances the clock, then lets the query results reach the screen (react-query hands them over on a timer).
const tick = (ms: number) => act(async () => {
  await vi.advanceTimersByTimeAsync(ms)
  await vi.advanceTimersByTimeAsync(1)
})

describe('ClientConversation', () => {
  beforeEach(() => { vi.useFakeTimers({ toFake: ['setTimeout', 'setInterval', 'clearTimeout', 'clearInterval', 'Date'] }) })
  afterEach(() => { vi.useRealTimers() })

  it('with no handoff (204) it is closed, and open it only says the client did not ask', async () => {
    setup({ active: undefined })
    await tick(0)
    expect(toggle()).toHaveAttribute('aria-expanded', 'false')
    expect(screen.queryByText('À espera')).not.toBeInTheDocument()
    fireEvent.click(toggle())
    await tick(0)
    expect(screen.getByText(/não pediu para falar com a equipa/)).toBeInTheDocument()
    expect(screen.queryByRole('textbox')).not.toBeInTheDocument()
  })

  it('when the handoff cannot be read it shows the error with a way to retry', async () => {
    setup({ activeError: new ApiError(500, ACTIVE_HANDOFF_PATH) })
    await tick(0)
    fireEvent.click(toggle())
    await tick(0)
    expect(screen.getByRole('alert')).toBeInTheDocument()
    expect(screen.getByRole('button', { name: 'Tentar de novo' })).toBeInTheDocument()
  })

  it('with a handoff waiting it opens by itself, with the badge, and shows the messages without notices', async () => {
    setup({ conversation: { id: ID, status: 'handed_off', messages: [
      msg('m1', 'user', 'Não percebo a medida'), msg('n1', 'notice', 'Aviso interno'), msg('m2', 'assistant', 'Posso ajudar'),
    ] } })
    await tick(0)
    expect(toggle()).toHaveAttribute('aria-expanded', 'true')
    expect(screen.getByText('À espera')).toBeInTheDocument()
    expect(screen.getByText('Não percebo a medida')).toBeInTheDocument()
    expect(screen.getByText('Posso ajudar')).toBeInTheDocument()
    expect(screen.queryByText('Aviso interno')).not.toBeInTheDocument()
    expect(screen.getByRole('list', { name: 'Mensagens da conversa' })).toHaveAttribute('aria-live', 'polite')
  })

  it('stays closed when the assessment is already validated, still showing the badge', async () => {
    setup({}, { validated: true })
    await tick(0)
    expect(toggle()).toHaveAttribute('aria-expanded', 'false')
    expect(screen.getByText('À espera')).toBeInTheDocument()
  })

  it('says there are no messages yet', async () => {
    setup({ conversation: { id: ID, status: 'handed_off', messages: [] } })
    await tick(0)
    expect(screen.getByText('Ainda não há mensagens.')).toBeInTheDocument()
  })

  it('sends the reply with Enter, clears the box and tells the typing marker to go', async () => {
    const { api } = setup()
    await tick(0)
    const box = screen.getByRole('textbox', { name: 'A sua resposta ao cliente' })
    fireEvent.change(box, { target: { value: 'Já lhe explico' } })
    fireEvent.keyDown(box, { key: 'Enter' })
    await tick(0)
    expect(screen.getByText('Já lhe explico', { selector: 'div' })).toBeInTheDocument()
    expect(box).toHaveValue('')
    expect(calls(api, replyPath(ID), 'POST')).toBe(1)
    expect(calls(api, typingPath(ID), 'DELETE')).toBe(1)
  })

  it.each([
    [404, 'Esta conversa já não está disponível.'],
    [409, 'A conversa foi devolvida ao assistente. Já não pode responder.'],
    [500, 'Não foi possível enviar a resposta. Tente de novo.'],
  ])('a reply refused with %s says so in plain words and keeps the text', async (status, text) => {
    setup({ replyError: new ApiError(status, replyPath(ID)) })
    await tick(0)
    const box = screen.getByRole('textbox', { name: 'A sua resposta ao cliente' })
    fireEvent.change(box, { target: { value: 'Olá' } })
    fireEvent.click(screen.getByRole('button', { name: 'Enviar mensagem' }))
    await tick(0)
    expect(screen.getByRole('alert')).toHaveTextContent(text)
    expect(box).toHaveValue('Olá')
  })

  it('polls for new messages every few seconds', async () => {
    const { state } = setup()
    await tick(0)
    state.conversation = { ...state.conversation, messages: [...state.conversation.messages, msg('m3', 'user', 'Ainda aí?')] }
    expect(screen.queryByText('Ainda aí?')).not.toBeInTheDocument()
    await tick(5000)
    expect(screen.getByText('Ainda aí?')).toBeInTheDocument()
  })

  it('when the conversation is handed back while open, the reply box is disabled and says so', async () => {
    const { state } = setup()
    await tick(0)
    expect(screen.getByRole('textbox', { name: 'A sua resposta ao cliente' })).toBeEnabled()
    state.active = undefined
    state.conversation = { ...state.conversation, status: 'open' }
    await tick(5000)
    expect(screen.getByText('A conversa foi devolvida ao assistente.')).toBeInTheDocument()
    expect(screen.getByRole('textbox', { name: 'A sua resposta ao cliente' })).toBeDisabled()
    expect(screen.getByText('Não percebo a medida')).toBeInTheDocument()
  })

  it('shows «O cliente está a escrever…» from the typing poll every 2 s', async () => {
    const { state, api } = setup()
    await tick(0)
    expect(screen.queryByText('O cliente está a escrever…')).not.toBeInTheDocument()
    state.typing = ['client']
    await tick(2000)
    expect(screen.getByText('O cliente está a escrever…')).toBeInTheDocument()
    expect(calls(api, typingPath(ID), undefined)).toBeGreaterThanOrEqual(2)
    state.typing = []
    await tick(2000)
    expect(screen.queryByText('O cliente está a escrever…')).not.toBeInTheDocument()
  })

  it('pings that the consultant is writing at most every 3 seconds', async () => {
    const { api } = setup()
    await tick(0)
    const box = screen.getByRole('textbox', { name: 'A sua resposta ao cliente' })
    fireEvent.change(box, { target: { value: 'a' } })
    fireEvent.change(box, { target: { value: 'ab' } })
    await tick(1000)
    fireEvent.change(box, { target: { value: 'abc' } })
    expect(calls(api, typingPath(ID), 'POST')).toBe(1)
    await tick(2500)
    fireEvent.change(box, { target: { value: 'abcd' } })
    expect(calls(api, typingPath(ID), 'POST')).toBe(2)
  })
})
