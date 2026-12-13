import { fireEvent, render, screen, within } from '@testing-library/react'
import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { describe, expect, it, vi } from 'vitest'
import { ApiError, PluginHostContext, type PluginHost } from '@alinha/plugin-sdk'
import { aiSuggestionsPath, type AiSuggestions } from '../aiSuggestions'
import { ASSESSMENT_ID, aiSuggestionsNone, aiSuggestionsReady, aiSuggestionsUnavailable, withRationale } from '../test/fixtures'
import { AiSuggestionsPanel } from './AiSuggestionsPanel'

type Api = PluginHost['api'] & ReturnType<typeof vi.fn>

/** A fake `api`: GET answers [initial]; any write answers [afterWrite]. */
function fakeApi(initial: AiSuggestions, afterWrite: AiSuggestions = initial): Api {
  return vi.fn(async (_path: string, init?: RequestInit) => (init?.method ? afterWrite : initial)) as unknown as Api
}

function renderPanel(api: Api, props: { validated?: boolean } = {}) {
  const host = { api } as unknown as PluginHost
  const client = new QueryClient({ defaultOptions: { queries: { retry: false }, mutations: { retry: false } } })
  return render(
    <QueryClientProvider client={client}>
      <PluginHostContext.Provider value={host}>
        <AiSuggestionsPanel assessmentId={ASSESSMENT_ID} {...props} />
      </PluginHostContext.Provider>
    </QueryClientProvider>,
  )
}

const writes = (api: Api) => api.mock.calls.filter(([, init]) => (init as RequestInit | undefined)?.method)

describe('AiSuggestionsPanel', () => {
  it('labels the panel and every suggestion as AI-generated', async () => {
    renderPanel(fakeApi(aiSuggestionsReady))
    expect(await screen.findByRole('heading', { name: 'Sugestões da IA' })).toBeInTheDocument()
    await screen.findByText('Ativar autenticação multifator')
    expect(screen.getAllByText('Gerado por IA')).toHaveLength(aiSuggestionsReady.items.length + 1)
    expect(screen.getByText(/A IA propõe uma ordem para as ações do plano em grupos de até 25, do nível mais básico para o mais exigente, e explica porquê\. É só uma proposta/)).toBeInTheDocument()
  })

  it('shows each suggestion with its ranks, title, rationale and sources, and the provenance footer', async () => {
    renderPanel(fakeApi(aiSuggestionsReady))
    expect(await screen.findByText('Posição sugerida: 2 (pelas regras: 1)')).toBeInTheDocument()
    expect(screen.getByText('Posição sugerida: 1 (pelas regras: 2)')).toBeInTheDocument()
    expect(screen.getByText('Ativar autenticação multifator')).toBeInTheDocument()
    expect(screen.getByText('Sem inventário não se sabe o que proteger.')).toBeInTheDocument()
    expect(screen.getByText('Fontes: NIS2 art. 21')).toBeInTheDocument()
    expect(screen.getAllByText('Por decidir')).toHaveLength(3)
    expect(screen.getByText(/Modelo claude-test · versão do pedido roadmap-order\.v1 · /)).toBeInTheDocument()
  })

  it('accepts one suggestion with PUT { decision: "accepted" } and shows it as accepted', async () => {
    const item = aiSuggestionsReady.items[0]
    const accepted = { ...aiSuggestionsReady, items: [{ ...item, decision: 'accepted' as const }, ...aiSuggestionsReady.items.slice(1)] }
    const api = fakeApi(aiSuggestionsReady, accepted)
    renderPanel(api)

    const [card] = await screen.findAllByRole('listitem')
    fireEvent.click(within(card).getByRole('button', { name: 'Aceitar' }))

    expect(await screen.findByText('Aceite')).toBeInTheDocument()
    const [[path, init]] = writes(api)
    expect(path).toBe(`${aiSuggestionsPath(ASSESSMENT_ID)}/items/${item.id}`)
    expect((init as RequestInit).method).toBe('PUT')
    expect(JSON.parse((init as RequestInit).body as string)).toEqual({ decision: 'accepted' })
  })

  it('rejects one suggestion with PUT { decision: "rejected" }', async () => {
    const api = fakeApi(aiSuggestionsReady)
    renderPanel(api)
    const [card] = await screen.findAllByRole('listitem')
    fireEvent.click(within(card).getByRole('button', { name: 'Rejeitar' }))
    await vi.waitFor(() => expect(writes(api)).toHaveLength(1))
    expect(JSON.parse(((writes(api)[0][1]) as RequestInit).body as string)).toEqual({ decision: 'rejected' })
  })

  it('shows decided suggestions as accepted or rejected', async () => {
    const [a, b, c] = aiSuggestionsReady.items
    renderPanel(fakeApi({ ...aiSuggestionsReady, items: [{ ...a, decision: 'accepted' }, { ...b, decision: 'rejected' }, c] }))
    expect(await screen.findByText('Aceite')).toBeInTheDocument()
    expect(screen.getByText('Rejeitada')).toBeInTheDocument()
    expect(screen.getByText('Por decidir')).toBeInTheDocument()
  })

  it('when the AI is unavailable it says the rule order stays, as an alert, and retries with POST', async () => {
    const api = fakeApi(aiSuggestionsUnavailable, aiSuggestionsReady)
    renderPanel(api)
    expect(await screen.findByRole('alert')).toHaveTextContent(
      'A IA não está disponível agora. O plano mantém a ordem calculada pelas regras. Pode tentar outra vez mais tarde.')
    const retry = screen.getByRole('button', { name: 'Tentar outra vez' })
    expect(retry).toBeEnabled()
    fireEvent.click(retry)
    expect(await screen.findByText('Ativar autenticação multifator')).toBeInTheDocument()
    expect(writes(api)[0]).toEqual([aiSuggestionsPath(ASSESSMENT_ID), { method: 'POST' }])
  })

  it('shows the rationale as text, never as HTML', async () => {
    renderPanel(fakeApi(withRationale('<img src=x onerror=alert(1)>')))
    expect(await screen.findByText('<img src=x onerror=alert(1)>')).toBeInTheDocument()
    expect(document.querySelector('img')).toBeNull()
  })

  it('asks for suggestions with POST when there are none, and says it may take a minute', async () => {
    let finish: (value: AiSuggestions) => void = () => {}
    const api = vi.fn((_path: string, init?: RequestInit) =>
      init?.method ? new Promise<AiSuggestions>((resolve) => { finish = resolve }) : Promise.resolve(aiSuggestionsNone)) as unknown as Api
    renderPanel(api)

    fireEvent.click(await screen.findByRole('button', { name: 'Pedir sugestões à IA' }))
    expect(await screen.findByText('A pedir sugestões à IA… pode demorar até dois minutos.')).toBeInTheDocument()
    expect(writes(api)[0]).toEqual([aiSuggestionsPath(ASSESSMENT_ID), { method: 'POST' }])

    finish(aiSuggestionsReady)
    expect(await screen.findByText('Ativar autenticação multifator')).toBeInTheDocument()
  })

  it('after validation it hides the buttons and says the suggestions are closed', async () => {
    renderPanel(fakeApi(aiSuggestionsReady), { validated: true })
    expect(await screen.findByText('As sugestões ficaram fechadas quando o plano foi validado.')).toBeInTheDocument()
    expect(screen.queryByRole('button')).not.toBeInTheDocument()
    expect(screen.getByText('Ativar autenticação multifator')).toBeInTheDocument()
  })

  it('after validation with no suggestions it offers no request either', async () => {
    renderPanel(fakeApi(aiSuggestionsNone), { validated: true })
    expect(await screen.findByText('As sugestões ficaram fechadas quando o plano foi validado.')).toBeInTheDocument()
    expect(screen.queryByRole('button')).not.toBeInTheDocument()
  })

  it('shows the error when the suggestions cannot be read, with a retry', async () => {
    const api = vi.fn(async () => { throw new ApiError(500, aiSuggestionsPath(ASSESSMENT_ID)) }) as unknown as Api
    renderPanel(api)
    expect(await screen.findByRole('alert')).toBeInTheDocument()
    expect(screen.getByRole('button', { name: 'Tentar de novo' })).toBeInTheDocument()
  })

  it('shows the error of a failed decision', async () => {
    const api = vi.fn(async (_path: string, init?: RequestInit) => {
      if (init?.method) throw new ApiError(409, 'x', undefined, { code: 'AI_SUGGESTIONS_CLOSED', detail: 'As sugestões da IA já não podem mudar: a avaliação já foi validada.' })
      return aiSuggestionsReady
    }) as unknown as Api
    renderPanel(api)
    const [card] = await screen.findAllByRole('listitem')
    fireEvent.click(within(card).getByRole('button', { name: 'Aceitar' }))
    expect(await screen.findByRole('alert')).toHaveTextContent('já não podem mudar')
  })

  it('asks for a new suggestion: discards the current one (DELETE), then asks the AI again (POST)', async () => {
    const api = fakeApi(aiSuggestionsReady, withRationale('Uma nova razão da IA.'))
    renderPanel(api)

    fireEvent.click(await screen.findByRole('button', { name: 'Pedir nova sugestão' }))

    expect(await screen.findByText('Uma nova razão da IA.')).toBeInTheDocument()
    expect(writes(api).map(([path, init]) => [path, (init as RequestInit).method])).toEqual([
      [aiSuggestionsPath(ASSESSMENT_ID), 'DELETE'],
      [aiSuggestionsPath(ASSESSMENT_ID), 'POST'],
    ])
  })

  it('with an accepted suggestion there is no new request, only how to get one', async () => {
    const [first, ...rest] = aiSuggestionsReady.items
    renderPanel(fakeApi({ ...aiSuggestionsReady, items: [{ ...first, decision: 'accepted' }, ...rest] }))

    expect(await screen.findByText('Para pedir outra proposta à IA, rejeite primeiro as sugestões que aceitou.')).toBeInTheDocument()
    expect(screen.queryByRole('button', { name: 'Pedir nova sugestão' })).not.toBeInTheDocument()
  })

  it('once validated no new suggestion can be asked for', async () => {
    renderPanel(fakeApi(aiSuggestionsReady), { validated: true })

    await screen.findByText('Ativar autenticação multifator')
    expect(screen.queryByRole('button', { name: 'Pedir nova sugestão' })).not.toBeInTheDocument()
  })

  it('when the new request fails after the discard, it says so and reloads the suggestions', async () => {
    let calls = 0
    const api = vi.fn(async (_path: string, init?: RequestInit) => {
      if (init?.method === 'POST') throw new ApiError(500, aiSuggestionsPath(ASSESSMENT_ID))
      if (init?.method === 'DELETE') return aiSuggestionsNone
      calls += 1
      return calls === 1 ? aiSuggestionsReady : aiSuggestionsNone
    }) as unknown as Api
    renderPanel(api)

    fireEvent.click(await screen.findByRole('button', { name: 'Pedir nova sugestão' }))

    expect(await screen.findByRole('alert')).toBeInTheDocument()
    expect(await screen.findByRole('button', { name: 'Pedir sugestões à IA' })).toBeInTheDocument()
  })
})
