import { act, fireEvent, screen, waitFor, within } from '@testing-library/react'
import { focusManager } from '@tanstack/react-query'
import { describe, expect, it, vi } from 'vitest'
import { ApiError, type PluginHost, type Problem } from '@alinha/plugin-sdk'
import type { AssistantAnswer } from '@alinha/ui'
import { answerPath, assessmentPath, type AnswerValue, type SavedAnswer } from '../api'
import { ASSESSMENT_ID, assessmentDetail, withoutVersion } from '../test/fixtures'
import { BASE, questionUrl, renderAt } from '../test/renderWithHost'

const saved = (questionId: string, answer: AnswerValue, answered = 2): SavedAnswer => ({
  questionId, answer, answeredAt: '2026-11-22T15:44:00Z', version: 2, progress: { answered, total: 5 },
})

function api(detail = assessmentDetail(), onSave?: (questionId: string, answer: AnswerValue) => Promise<SavedAnswer>) {
  return vi.fn(async (path: string, init?: RequestInit) => {
    if (path === ASSISTANT_PATH && init?.method === 'POST') return assistantAnswer()
    if (path === assessmentPath(ASSESSMENT_ID) && !init?.method) return detail
    const match = path.match(/\/answers\/(.+)$/)
    if (match && init?.method === 'PUT') {
      const { answer } = JSON.parse(init.body as string) as { answer: AnswerValue }
      return (onSave ?? (async (id, a) => saved(id, a)))(decodeURIComponent(match[1]), answer)
    }
    throw new Error(`unexpected API call: ${init?.method ?? 'GET'} ${path}`)
  }) as unknown as PluginHost['api'] & ReturnType<typeof vi.fn>
}

/** The detail with one question's answer replaced, as another tab or person ([answeredBy], when given) left it. */
const changedElsewhere = (questionId: string, answer: AnswerValue, answeredBy?: string | null) => {
  const detail = assessmentDetail()
  const by = answeredBy === undefined ? {} : { answeredBy, answeredAt: '2026-11-22T15:44:00Z' }
  return {
    ...detail,
    controls: detail.controls.map((c) => ({
      ...c,
      questions: c.questions.map((q) => (q.id === questionId ? { ...q, answer, version: q.version + 1, ...by } : q)),
    })),
  }
}

/**
 * A server where [answeredBy] already saved "Em parte" on GR.CO-3-B-Q1 (version 2): the first save is refused with
 * 409 and the saved answer in the body, later ones are stored. Names resolve `u2` to Ana Costa unless [namesDown].
 */
function changedByApi(answeredBy: string | null, { namesDown = false } = {}) {
  let detail = assessmentDetail()
  let refused = false
  return vi.fn(async (path: string, init?: RequestInit) => {
    if (path === '/users/names') {
      if (namesDown) throw new ApiError(503, path, undefined, { code: 'IDENTITY_UNAVAILABLE' })
      return { names: { u2: { name: 'Ana Costa', kind: 'person' } } }
    }
    if (path === assessmentPath(ASSESSMENT_ID) && !init?.method) return detail
    if (init?.method === 'PUT') {
      const { answer } = JSON.parse(init.body as string) as { answer: AnswerValue }
      if (refused) return { ...saved('GR.CO-3-B-Q1', answer), version: 3 }
      refused = true
      detail = changedElsewhere('GR.CO-3-B-Q1', 'partial', answeredBy)
      const problem = { code: 'ANSWER_CHANGED', detail: 'Alterada.', answer: 'partial', answeredAt: '2026-11-22T15:44:00Z', version: 2 }
      throw new ApiError(409, path, undefined, problem as Problem)
    }
    throw new Error(`unexpected API call: ${init?.method ?? 'GET'} ${path}`)
  }) as unknown as PluginHost['api'] & ReturnType<typeof vi.fn>
}

const putBodies = (fn: ReturnType<typeof vi.fn>) =>
  fn.mock.calls.filter(([, init]) => (init as RequestInit | undefined)?.method === 'PUT')
    .map(([, init]) => {
      const { answer, version } = JSON.parse((init as RequestInit).body as string) as { answer: AnswerValue; version: number }
      return { answer, version }
    })
const detailGets = (fn: ReturnType<typeof vi.fn>) =>
  fn.mock.calls.filter(([path, init]) => path === assessmentPath(ASSESSMENT_ID) && !(init as RequestInit | undefined)?.method).length
const ASSISTANT_PATH = '/ai/assistant/ask'

/** What the legal assistant answers: FR21's answer shape, cited and labelled. */
const assistantAnswer = (): AssistantAnswer => ({
  text: 'A autenticação multifator pede um segundo fator [Decreto-Lei n.º 125/2025, artigo 27.º].',
  sources: ['Decreto-Lei n.º 125/2025, artigo 27.º'],
  notAnswered: false,
  aiGenerated: true,
  generatedAt: '2026-12-02T10:00:00Z',
})

const putCalls = (fn: ReturnType<typeof vi.fn>) =>
  fn.mock.calls.filter(([, init]) => (init as RequestInit | undefined)?.method === 'PUT')
    .map(([path, init]) => [path, JSON.parse((init as RequestInit).body as string).answer])

describe('QuestionPage', () => {
  it('«Explicar com IA» sends the question on screen and shows the labelled answer beside it, with no choice made', async () => {
    const fn = api()
    renderAt(questionUrl(ASSESSMENT_ID, 'PR.GA-3-B-Q1'), { host: { api: fn } })

    fireEvent.click(await screen.findByRole('button', { name: 'Explicar com IA' }))

    expect(await screen.findByText(/segundo fator \[Decreto-Lei n.º 125\/2025/)).toBeInTheDocument()
    const [, init] = fn.mock.calls.find(([path]) => path === ASSISTANT_PATH)!
    const sent = JSON.parse((init as RequestInit).body as string).question as string
    expect(sent).toMatch(/^Explica em linguagem simples/)
    // The question on screen goes once: the typed path's addition is not appended to the explanation.
    expect(sent.match(/«/g)).toHaveLength(1)
    expect(screen.queryByRole('link', { name: /mailto|e-mail/i })).not.toBeInTheDocument()
    expect(screen.getByText(/Gerado por IA . apenas informativo/)).toBeInTheDocument()
    expect(screen.getByRole('list', { name: 'Fontes da resposta' })).toBeInTheDocument()
    expect(putCalls(fn)).toEqual([])
    // The dark card keeps only the meaning and the example, no AI.
    expect(screen.getByRole('radio', { name: /^Em parte/ })).not.toBeChecked()
  })

  it('«Que provas devo ter?» asks about the evidence, and a follow-up asks again grounded on the same control', async () => {
    const fn = api()
    renderAt(questionUrl(ASSESSMENT_ID, 'PR.GA-3-B-Q1'), { host: { api: fn } })

    fireEvent.click(await screen.findByRole('button', { name: 'Que provas devo ter?' }))
    const input = await screen.findByRole('textbox', { name: 'A sua pergunta' })
    fireEvent.change(input, { target: { value: 'E um exemplo?' } })
    fireEvent.submit(input.closest('form')!)

    await waitFor(() => expect(fn.mock.calls.filter(([path]) => path === ASSISTANT_PATH)).toHaveLength(2))
    const bodies = fn.mock.calls.filter(([path]) => path === ASSISTANT_PATH).map(([, init]) => JSON.parse((init as RequestInit).body as string))
    expect(bodies[0].question).toMatch(/^Que provas/)
    expect(bodies[1]).toMatchObject({ question: 'E um exemplo?', controlId: expect.any(String) })
    expect(putCalls(fn)).toEqual([])
  })

  it('does not take 1-4 or Enter as answers while typing in the AI follow-up', async () => {
    const fn = api()
    renderAt(questionUrl(ASSESSMENT_ID, 'PR.GA-3-B-Q1'), { host: { api: fn } })
    fireEvent.click(await screen.findByRole('button', { name: 'Explicar com IA' }))
    const input = await screen.findByRole('textbox', { name: 'A sua pergunta' })

    fireEvent.keyDown(input, { key: '1' })
    fireEvent.keyDown(input, { key: 'Enter' })

    expect(putCalls(fn)).toEqual([])
    expect(screen.getByRole('radio', { name: /^Em parte/ })).not.toBeChecked()
  })

  it('cuts a long question to fit the assistant limit', async () => {
    const detail = assessmentDetail()
    const long = { ...detail, controls: detail.controls.map((c) => ({ ...c, questions: c.questions.map((q) => ({ ...q, text: 'a'.repeat(1200) })) })) }
    const fn = api(long)
    renderAt(questionUrl(ASSESSMENT_ID, 'PR.GA-3-B-Q1'), { host: { api: fn } })
    const sent = () => fn.mock.calls.filter(([path]) => path === ASSISTANT_PATH)
      .map(([, init]) => JSON.parse((init as RequestInit).body as string).question as string)

    fireEvent.click(await screen.findByRole('button', { name: 'Explicar com IA' }))
    await waitFor(() => expect(sent()).toHaveLength(1))

    for (const question of sent()) {
      expect(question).toHaveLength(1000)
      expect(question).toMatch(/«a+…»$/)
    }
  })

  it('says why an explanation failed and lets the person try again', async () => {
    const unavailable = 'O assistente não está disponível de momento.'
    const fn = vi.fn(async (path: string, init?: RequestInit) => {
      if (path === assessmentPath(ASSESSMENT_ID) && !init?.method) return assessmentDetail()
      if (path === ASSISTANT_PATH) throw new ApiError(503, path, undefined, { code: 'ASSISTANT_UNAVAILABLE', detail: unavailable })
      throw new Error(`unexpected API call: ${path}`)
    }) as unknown as PluginHost['api']
    renderAt(questionUrl(ASSESSMENT_ID, 'PR.GA-3-B-Q1'), { host: { api: fn } })

    fireEvent.click(await screen.findByRole('button', { name: 'Explicar com IA' }))

    expect((await screen.findByText(unavailable)).closest('[role="alert"]')).not.toBeNull()
    expect(screen.getByRole('button', { name: 'Tentar de novo' })).toBeEnabled()
  })

  it('no longer offers the «Perguntar ao assistente» button: the chat widget replaces it', async () => {
    renderAt(questionUrl(ASSESSMENT_ID, 'PR.GA-3-B-Q1'), { host: { api: api() } })

    await screen.findByRole('heading', { level: 1, name: 'Pergunta 1 de 1' })
    expect(screen.queryByRole('button', { name: 'Perguntar ao assistente' })).not.toBeInTheDocument()
  })

  it('no longer offers the «Perguntar ao assistente» button: the chat widget replaces it', async () => {
    renderAt(questionUrl(ASSESSMENT_ID, 'PR.GA-3-B-Q1'), { host: { api: api() } })

    await screen.findByRole('heading', { level: 1, name: 'Pergunta 1 de 1' })
    expect(screen.queryByRole('button', { name: 'Perguntar ao assistente' })).not.toBeInTheDocument()
  })

  it('does not offer the assistant to someone without assistant:ask', async () => {
    renderAt(questionUrl(ASSESSMENT_ID, 'PR.GA-3-B-Q1'), {
      host: { api: api(), can: (resource) => resource !== 'assistant' },
    })

    await screen.findByRole('heading', { level: 1, name: 'Pergunta 1 de 1' })
    expect(screen.queryByRole('button', { name: 'Perguntar ao assistente' })).not.toBeInTheDocument()
    expect(screen.queryByRole('button', { name: 'Explicar com IA' })).not.toBeInTheDocument()
    // The team's explanation stays in the help block.
    const help = screen.getByRole('region', { name: 'Ajuda com esta pergunta' })
    expect(within(help).getByText('Explicação de PR.GA-3-B-Q1.')).toBeInTheDocument()
  })

  it('puts the explanation, example and the AI in one help block', async () => {
    renderAt(questionUrl(ASSESSMENT_ID, 'PR.GA-3-B-Q1'), { host: { api: api() } })

    const help = await screen.findByRole('region', { name: 'Ajuda com esta pergunta' })
    expect(within(help).getByRole('heading', { name: 'O que significa esta pergunta?' })).toBeInTheDocument()
    expect(within(help).getByText('Exemplo de PR.GA-3-B-Q1.')).toBeInTheDocument()
    expect(within(help).getByRole('button', { name: 'Explicar com IA' })).toBeInTheDocument()
  })

  it('shows the question, its position, the explanation and the example', async () => {
    renderAt(questionUrl(ASSESSMENT_ID, 'PR.GA-3-B-Q1'), { host: { api: api() } })

    expect(await screen.findByRole('heading', { level: 1, name: 'Pergunta 1 de 1' })).toBeInTheDocument()
    expect(screen.getByRole('heading', { name: 'Os acessos remotos pedem um segundo fator, além da palavra-passe?' })).toBeInTheDocument()
    expect(screen.getByText('Pergunta técnica')).toBeInTheDocument()
    expect(screen.getByText('Explicação de PR.GA-3-B-Q1.')).toBeInTheDocument()
    expect(screen.getByText('Exemplo de PR.GA-3-B-Q1.')).toBeInTheDocument()
    expect(screen.getByRole('radio', { name: /^Não sei/ })).toBeInTheDocument()
  })

  it('shows the saved answer as chosen', async () => {
    renderAt(questionUrl(ASSESSMENT_ID, 'GR.CO-3-B-Q1'), { host: { api: api() } })

    expect(await screen.findByRole('radio', { name: /^Sim/ })).toBeChecked()
    expect(screen.queryByText('Pergunta técnica')).not.toBeInTheDocument()
    expect(screen.getByText('Pergunta de gestão')).toBeInTheDocument()
  })

  it('saves the answer as soon as it is chosen, and says so', async () => {
    const fn = api()
    renderAt(questionUrl(ASSESSMENT_ID, 'GR.CO-3-B-Q2'), { host: { api: fn } })

    fireEvent.click(await screen.findByRole('radio', { name: /^Em parte/ }))

    expect(await screen.findByText(/Resposta guardada às 15:44/)).toBeInTheDocument()
    expect(putCalls(fn)).toEqual([[answerPath(ASSESSMENT_ID, 'GR.CO-3-B-Q2'), 'partial']])
    // The progress bar follows the saved answer without reloading the assessment.
    expect(screen.getByRole('progressbar', { name: 'Progresso da avaliação' })).toHaveAttribute('aria-valuenow', '2')
  })

  describe('a suggested answer from a provider (item 18)', () => {
    const withSuggestion = () => {
      const detail = assessmentDetail()
      return {
        ...detail,
        controls: detail.controls.map((c) => ({
          ...c,
          questions: c.questions.map((q) => (q.id === 'GR.CO-3-B-Q2'
            ? { ...q, suggestion: { answer: 'partial' as const, provider: 'external-surface', basis: 'passed' as const, basedOn: '2026-12-11T10:00:00Z' } }
            : q)),
        })),
      }
    }

    it('shows where it comes from and saves nothing until the person confirms', async () => {
      const fn = api(withSuggestion())
      renderAt(questionUrl(ASSESSMENT_ID, 'GR.CO-3-B-Q2'), { host: { api: fn } })

      const note = await screen.findByRole('note')
      expect(note).toHaveTextContent('Sugerido pela verificação do site em')
      expect(note).toHaveTextContent('Em parte')
      expect(putCalls(fn)).toEqual([])

      fireEvent.click(screen.getByRole('button', { name: 'Usar esta resposta' }))

      await waitFor(() => expect(putCalls(fn)).toEqual([[answerPath(ASSESSMENT_ID, 'GR.CO-3-B-Q2'), 'partial']]))
      expect(screen.queryByRole('note')).not.toBeInTheDocument()
    })

    it('goes away when ignored, and the question stays unanswered', async () => {
      const fn = api(withSuggestion())
      renderAt(questionUrl(ASSESSMENT_ID, 'GR.CO-3-B-Q2'), { host: { api: fn } })

      fireEvent.click(await screen.findByRole('button', { name: 'Ignorar' }))

      expect(screen.queryByRole('note')).not.toBeInTheDocument()
      expect(screen.getByRole('radio', { name: /^Em parte/ })).not.toBeChecked()
      expect(putCalls(fn)).toEqual([])
    })

    it('is not shown on a question without one', async () => {
      renderAt(questionUrl(ASSESSMENT_ID, 'GR.CO-3-B-Q2'), { host: { api: api() } })

      await screen.findByRole('radio', { name: /^Sim/ })
      expect(screen.queryByRole('note')).not.toBeInTheDocument()
    })
  })

  it('sends quick changes one at a time and keeps the last one', async () => {
    let release: () => void = () => {}
    const first = new Promise<void>((resolve) => { release = resolve })
    let calls = 0
    const fn = api(assessmentDetail(), async (id, answer) => {
      if (++calls === 1) await first
      return saved(id, answer)
    })
    renderAt(questionUrl(ASSESSMENT_ID, 'GR.CO-3-B-Q2'), { host: { api: fn } })

    fireEvent.click(await screen.findByRole('radio', { name: /^Não(?! sei)/ }))
    await waitFor(() => expect(putCalls(fn)).toHaveLength(1))
    fireEvent.click(screen.getByRole('radio', { name: /^Em parte/ }))
    fireEvent.click(screen.getByRole('radio', { name: /^Sim/ }))
    expect(putCalls(fn)).toHaveLength(1)
    await act(async () => { release() })

    await waitFor(() => expect(putCalls(fn).map(([, a]) => a)).toEqual(['no', 'yes']))
    expect(screen.getByRole('radio', { name: /^Sim/ })).toBeChecked()
  })

  it('does not leave the question while a save is on its way, so the last choice is not lost', async () => {
    let release: () => void = () => {}
    const first = new Promise<void>((resolve) => { release = resolve })
    let calls = 0
    const fn = api(assessmentDetail(), async (id, answer) => {
      if (++calls === 1) await first
      return saved(id, answer)
    })
    const { router } = renderAt(questionUrl(ASSESSMENT_ID, 'GR.CO-3-B-Q2'), { host: { api: fn } })

    fireEvent.click(await screen.findByRole('radio', { name: /^Não(?! sei)/ }))
    await waitFor(() => expect(putCalls(fn)).toHaveLength(1))
    fireEvent.click(screen.getByRole('radio', { name: /^Sim/ }))
    for (const name of ['Seguinte', 'Anterior', 'Guardar e continuar depois']) {
      expect(screen.getByRole('button', { name })).toBeDisabled()
    }
    fireEvent.click(screen.getByRole('button', { name: 'Seguinte' }))
    expect(router.state.location.pathname).toBe(questionUrl(ASSESSMENT_ID, 'GR.CO-3-B-Q2'))

    await act(async () => { release() })
    await waitFor(() => expect(putCalls(fn).map(([, a]) => a)).toEqual(['no', 'yes']))
    await waitFor(() => expect(screen.getByRole('button', { name: 'Seguinte' })).toBeEnabled())
    fireEvent.click(screen.getByRole('button', { name: 'Seguinte' }))
    await waitFor(() => expect(router.state.location.pathname).toBe(questionUrl(ASSESSMENT_ID, 'ID.GA-1-B-Q1')))
  })

  it('holds a move away from the page until the last choice is saved', async () => {
    let release: () => void = () => {}
    const pending = new Promise<void>((resolve) => { release = resolve })
    const fn = api(assessmentDetail(), async (id, answer) => { await pending; return saved(id, answer) })
    const { router } = renderAt(questionUrl(ASSESSMENT_ID, 'GR.CO-3-B-Q2'), { host: { api: fn } })

    fireEvent.click(await screen.findByRole('radio', { name: /^Sim/ }))
    await waitFor(() => expect(putCalls(fn)).toHaveLength(1))
    await act(async () => { await router.navigate(BASE) })
    expect(router.state.location.pathname).toBe(questionUrl(ASSESSMENT_ID, 'GR.CO-3-B-Q2'))

    await act(async () => { release() })
    await waitFor(() => expect(router.state.location.pathname).toBe(BASE))
  })

  it('cancels a held move when the save fails, so the error and the saved answer stay in view', async () => {
    let reject: (error: unknown) => void = () => {}
    const pending = new Promise<never>((_, fail) => { reject = fail })
    const fn = api(assessmentDetail(), async () => pending)
    const { router } = renderAt(questionUrl(ASSESSMENT_ID, 'GR.CO-3-B-Q1'), { host: { api: fn } })

    fireEvent.click(await screen.findByRole('radio', { name: /^Não(?! sei)/ }))
    await waitFor(() => expect(putCalls(fn)).toHaveLength(1))
    await act(async () => { await router.navigate(BASE) })
    expect(router.state.location.pathname).toBe(questionUrl(ASSESSMENT_ID, 'GR.CO-3-B-Q1'))

    await act(async () => {
      reject(new ApiError(409, 'x', undefined, { code: 'ASSESSMENT_NOT_EDITABLE', detail: 'A avaliação já foi submetida.' }))
    })

    expect(await screen.findByText('A avaliação já foi submetida.')).toBeInTheDocument()
    await waitFor(() => expect(screen.getByRole('radio', { name: /^Sim/ })).toBeChecked())
    expect(router.state.location.pathname).toBe(questionUrl(ASSESSMENT_ID, 'GR.CO-3-B-Q1'))
    // Moving again goes through: nothing is on its way any more.
    await act(async () => { await router.navigate(BASE) })
    await waitFor(() => expect(router.state.location.pathname).toBe(BASE))
  })

  it('asks before closing the tab only while a save is on its way', async () => {
    let release: () => void = () => {}
    const pending = new Promise<void>((resolve) => { release = resolve })
    const fn = api(assessmentDetail(), async (id, answer) => { await pending; return saved(id, answer) })
    renderAt(questionUrl(ASSESSMENT_ID, 'GR.CO-3-B-Q2'), { host: { api: fn } })
    const closing = () => {
      const event = new Event('beforeunload', { cancelable: true })
      window.dispatchEvent(event)
      return event.defaultPrevented
    }

    fireEvent.click(await screen.findByRole('radio', { name: /^Sim/ }))
    await waitFor(() => expect(putCalls(fn)).toHaveLength(1))
    expect(closing()).toBe(true)

    await act(async () => { release() })
    await screen.findByText(/Resposta guardada às/)
    expect(closing()).toBe(false)
  })

  it('answers with keys 1 to 4 and goes on with Enter', async () => {
    const fn = api()
    const { router } = renderAt(questionUrl(ASSESSMENT_ID, 'GR.CO-3-B-Q2'), { host: { api: fn } })
    await screen.findByRole('radio', { name: /^Em parte/ })
    expect(screen.getByText(/Pelo teclado: 1 a 4 escolhem a resposta/)).toBeInTheDocument()

    fireEvent.keyDown(document.body, { key: '2' })
    expect(screen.getByRole('radio', { name: /^Em parte/ })).toBeChecked()
    await waitFor(() => expect(putCalls(fn)).toEqual([[answerPath(ASSESSMENT_ID, 'GR.CO-3-B-Q2'), 'partial']]))
    await screen.findByText(/Resposta guardada/)

    fireEvent.keyDown(document.body, { key: 'Enter' })
    await waitFor(() => expect(router.state.location.pathname).toBe(questionUrl(ASSESSMENT_ID, 'ID.GA-1-B-Q1')))
  })

  it('leaves Enter to a focused button and ignores keys with a modifier', async () => {
    const { router } = renderAt(questionUrl(ASSESSMENT_ID, 'GR.CO-3-B-Q2'), { host: { api: api() } })
    const previous = await screen.findByRole('button', { name: 'Anterior' })

    fireEvent.keyDown(previous, { key: 'Enter' })
    fireEvent.keyDown(document.body, { key: '1', ctrlKey: true })
    expect(router.state.location.pathname).toBe(questionUrl(ASSESSMENT_ID, 'GR.CO-3-B-Q2'))
    expect(screen.getByRole('radio', { name: /^Sim/ })).not.toBeChecked()
  })

  it('ignores a held key, so a held Enter does not skip question after question', async () => {
    const fn = api()
    const { router } = renderAt(questionUrl(ASSESSMENT_ID, 'GR.CO-3-B-Q2'), { host: { api: fn } })
    await screen.findByRole('radio', { name: /^Em parte/ })

    fireEvent.keyDown(document.body, { key: '1', repeat: true })
    fireEvent.keyDown(document.body, { key: 'Enter', repeat: true })

    expect(screen.getByRole('radio', { name: /^Sim/ })).not.toBeChecked()
    expect(putCalls(fn)).toEqual([])
    expect(router.state.location.pathname).toBe(questionUrl(ASSESSMENT_ID, 'GR.CO-3-B-Q2'))
  })

  it('ignores the keys while a dialog is open', async () => {
    const fn = api()
    const { router } = renderAt(questionUrl(ASSESSMENT_ID, 'GR.CO-3-B-Q2'), { host: { api: fn } })
    await screen.findByRole('radio', { name: /^Em parte/ })
    const dialog = document.body.appendChild(document.createElement('div'))
    dialog.setAttribute('role', 'dialog')

    fireEvent.keyDown(document.body, { key: '1' })
    fireEvent.keyDown(document.body, { key: 'Enter' })

    expect(screen.getByRole('radio', { name: /^Sim/ })).not.toBeChecked()
    expect(router.state.location.pathname).toBe(questionUrl(ASSESSMENT_ID, 'GR.CO-3-B-Q2'))
    dialog.remove()
  })

  it('keeps the keys when a dialog is only mounted, hidden', async () => {
    const fn = api()
    renderAt(questionUrl(ASSESSMENT_ID, 'GR.CO-3-B-Q2'), { host: { api: fn } })
    await screen.findByRole('radio', { name: /^Em parte/ })
    const hidden = document.body.appendChild(document.createElement('div'))
    hidden.hidden = true
    hidden.appendChild(document.createElement('div')).setAttribute('role', 'dialog')

    fireEvent.keyDown(document.body, { key: '1' })

    expect(screen.getByRole('radio', { name: /^Sim/ })).toBeChecked()
    hidden.remove()
  })

  it('does not offer the keys for a single option', async () => {
    const detail = assessmentDetail()
    const [first] = detail.controls
    const one = { ...first, questions: first.questions.map((q) => q.id === 'GR.CO-3-B-Q2' ? { ...q, options: ['yes'] as AnswerValue[] } : q) }
    renderAt(questionUrl(ASSESSMENT_ID, 'GR.CO-3-B-Q2'), { host: { api: api({ ...detail, controls: [one, ...detail.controls.slice(1)] }) } })

    await screen.findByRole('radio', { name: /^Sim/ })
    expect(screen.queryByText(/Pelo teclado/)).not.toBeInTheDocument()
  })

  it('only takes the digits of the options a question has', async () => {
    const detail = assessmentDetail()
    const [first] = detail.controls
    const three = { ...first, questions: first.questions.map((q) => q.id === 'GR.CO-3-B-Q2' ? { ...q, options: ['yes', 'no', 'unknown'] as AnswerValue[] } : q) }
    const fn = api({ ...detail, controls: [three, ...detail.controls.slice(1)] })
    renderAt(questionUrl(ASSESSMENT_ID, 'GR.CO-3-B-Q2'), { host: { api: fn } })
    await screen.findByRole('radio', { name: /^Sim/ })
    expect(screen.getByText(/Pelo teclado: 1 a 3 escolhem a resposta/)).toBeInTheDocument()

    fireEvent.keyDown(document.body, { key: '4' })
    expect(putCalls(fn)).toEqual([])

    fireEvent.keyDown(document.body, { key: '3' })
    await waitFor(() => expect(putCalls(fn)).toEqual([[answerPath(ASSESSMENT_ID, 'GR.CO-3-B-Q2'), 'unknown']]))
  })

  it('goes back to the saved answer when a save fails', async () => {
    const fn = api(assessmentDetail(), async () => { throw new ApiError(409, 'x', undefined, { code: 'ASSESSMENT_NOT_EDITABLE', detail: 'A avaliação já foi submetida.' }) })
    renderAt(questionUrl(ASSESSMENT_ID, 'GR.CO-3-B-Q1'), { host: { api: fn } })

    fireEvent.click(await screen.findByRole('radio', { name: /^Não(?! sei)/ }))

    expect(await screen.findByText('A avaliação já foi submetida.')).toBeInTheDocument()
    await waitFor(() => expect(screen.getByRole('radio', { name: /^Sim/ })).toBeChecked())
  })

  it('sends the version of the answer it shows, then the version the server returned', async () => {
    const fn = api()
    renderAt(questionUrl(ASSESSMENT_ID, 'GR.CO-3-B-Q1'), { host: { api: fn } })

    fireEvent.click(await screen.findByRole('radio', { name: /^Em parte/ }))
    await screen.findByText(/Resposta guardada/)
    fireEvent.click(screen.getByRole('radio', { name: /^Não(?! sei)/ }))

    await waitFor(() => expect(putBodies(fn)).toEqual([{ answer: 'partial', version: 1 }, { answer: 'no', version: 2 }]))
  })

  it('two tabs: picking the answer this tab still shows gets 409 and shows the answer the server has', async () => {
    let detail = assessmentDetail()
    const fn = vi.fn(async (path: string, init?: RequestInit) => {
      if (path === assessmentPath(ASSESSMENT_ID) && !init?.method) return detail
      detail = changedElsewhere('GR.CO-3-B-Q1', 'partial')
      throw new ApiError(409, path, undefined, { code: 'ANSWER_CHANGED', detail: 'Alterada.' })
    }) as unknown as PluginHost['api'] & ReturnType<typeof vi.fn>
    renderAt(questionUrl(ASSESSMENT_ID, 'GR.CO-3-B-Q1'), { host: { api: fn } })

    // This tab shows "Sim" (version 1); another tab already saved "Em parte".
    fireEvent.click(await screen.findByRole('radio', { name: /^Sim/ }))

    await waitFor(() => expect(putBodies(fn)).toEqual([{ answer: 'yes', version: 1 }]))
    await waitFor(() => expect(screen.getByRole('radio', { name: /^Em parte/ })).toBeChecked())
  })

  it('picking the answer already shown, when nothing changed, saves it and keeps it', async () => {
    const fn = api(assessmentDetail(), async (id, a) => ({ ...saved(id, a), version: 1 }))
    renderAt(questionUrl(ASSESSMENT_ID, 'GR.CO-3-B-Q1'), { host: { api: fn } })

    fireEvent.click(await screen.findByRole('radio', { name: /^Sim/ }))

    await screen.findByText(/Resposta guardada/)
    expect(putBodies(fn)).toEqual([{ answer: 'yes', version: 1 }])
    expect(screen.getByRole('radio', { name: /^Sim/ })).toBeChecked()
  })

  it('the digit key of the answer already shown saves it too', async () => {
    const fn = api(assessmentDetail(), async (id, a) => ({ ...saved(id, a), version: 1 }))
    renderAt(questionUrl(ASSESSMENT_ID, 'GR.CO-3-B-Q1'), { host: { api: fn } })
    expect(await screen.findByRole('radio', { name: /^Sim/ })).toBeChecked()

    fireEvent.keyDown(document.body, { key: '1' })

    await waitFor(() => expect(putBodies(fn)).toEqual([{ answer: 'yes', version: 1 }]))
  })

  it('picking the answer shown again while its save is on its way sends nothing more', async () => {
    let release = () => {}
    const fn = api(assessmentDetail(), (id, a) => new Promise((resolve) => { release = () => resolve(saved(id, a)) }))
    renderAt(questionUrl(ASSESSMENT_ID, 'GR.CO-3-B-Q1'), { host: { api: fn } })
    fireEvent.click(await screen.findByRole('radio', { name: /^Não(?! sei)/ }))
    await waitFor(() => expect(putBodies(fn)).toHaveLength(1))

    fireEvent.click(screen.getByRole('radio', { name: /^Não(?! sei)/ }))
    await act(async () => { release() })

    await screen.findByText(/Resposta guardada/)
    expect(putBodies(fn)).toEqual([{ answer: 'no', version: 1 }])
  })

  it('on a save refused because the answer changed elsewhere, says so and shows the answer the server has (as#38)', async () => {
    let detail = assessmentDetail()
    const fn = vi.fn(async (path: string, init?: RequestInit) => {
      if (path === assessmentPath(ASSESSMENT_ID) && !init?.method) return detail
      detail = changedElsewhere('GR.CO-3-B-Q1', 'partial')
      throw new ApiError(409, path, undefined, { code: 'ANSWER_CHANGED', detail: 'Esta resposta foi alterada entretanto.' })
    }) as unknown as PluginHost['api'] & ReturnType<typeof vi.fn>
    renderAt(questionUrl(ASSESSMENT_ID, 'GR.CO-3-B-Q1'), { host: { api: fn } })

    fireEvent.click(await screen.findByRole('radio', { name: /^Não(?! sei)/ }))

    // This 409 has no saved answer in its body: the notice waits for the reload, which has no author.
    expect(await screen.findByText('Esta resposta foi alterada entretanto. A resposta guardada é «Em parte».')).toBeInTheDocument()
    await waitFor(() => expect(screen.getByRole('radio', { name: /^Em parte/ })).toBeChecked())
  })

  it('on 409, says who changed the answer and which answer is saved', async () => {
    renderAt(questionUrl(ASSESSMENT_ID, 'GR.CO-3-B-Q1'), { host: { api: changedByApi('u2') } })

    fireEvent.click(await screen.findByRole('radio', { name: /^Não(?! sei)/ }))

    expect(await screen.findByText(/^Ana Costa alterou esta resposta às \d{2}:\d{2}\. A resposta guardada é «Em parte»\.$/)).toBeInTheDocument()
    expect(screen.getByRole('radio', { name: /^Em parte/ })).toBeChecked()
  })

  it('on 409 caused by another tab of the same person, says so', async () => {
    renderAt(questionUrl(ASSESSMENT_ID, 'GR.CO-3-B-Q1'), { host: { api: changedByApi('u1') } })

    fireEvent.click(await screen.findByRole('radio', { name: /^Não(?! sei)/ }))

    expect(await screen.findByText(/^Mudou esta resposta noutro separador às \d{2}:\d{2}\. A resposta guardada é «Em parte»\.$/)).toBeInTheDocument()
  })

  it('on 409, still says the answer changed when names cannot be loaded, never with the account id', async () => {
    renderAt(questionUrl(ASSESSMENT_ID, 'GR.CO-3-B-Q1'), { host: { api: changedByApi('u2', { namesDown: true }) } })

    fireEvent.click(await screen.findByRole('radio', { name: /^Não(?! sei)/ }))

    expect(await screen.findByText(/^Utilizador alterou esta resposta às \d{2}:\d{2}\. A resposta guardada é «Em parte»\.$/)).toBeInTheDocument()
    expect(screen.queryByText(/u2/)).not.toBeInTheDocument()
  })

  it('after the notice, picking an answer again sends the new version and clears the notice', async () => {
    const fn = changedByApi('u2')
    renderAt(questionUrl(ASSESSMENT_ID, 'GR.CO-3-B-Q1'), { host: { api: fn } })
    fireEvent.click(await screen.findByRole('radio', { name: /^Não(?! sei)/ }))
    await screen.findByText(/alterou esta resposta/)

    fireEvent.click(screen.getByRole('radio', { name: /^Não(?! sei)/ }))

    await waitFor(() => expect(putBodies(fn)).toEqual([{ answer: 'no', version: 1 }, { answer: 'no', version: 2 }]))
    await waitFor(() => expect(screen.queryByText(/alterou esta resposta/)).not.toBeInTheDocument())
    expect(screen.getByRole('radio', { name: /^Não(?! sei)/ })).toBeChecked()
  })

  it('catches up with an answer reloaded while its own save was still on its way', async () => {
    let detail = assessmentDetail()
    let refuse = () => {}
    const fn = vi.fn(async (path: string, init?: RequestInit) => {
      if (path === assessmentPath(ASSESSMENT_ID) && !init?.method) return detail
      return new Promise((_, reject) => {
        refuse = () => reject(new ApiError(409, path, undefined, { code: 'ANSWER_CHANGED', detail: 'Alterada.' }))
      })
    }) as unknown as PluginHost['api'] & ReturnType<typeof vi.fn>
    renderAt(questionUrl(ASSESSMENT_ID, 'GR.CO-3-B-Q1'), { host: { api: fn } })
    fireEvent.click(await screen.findByRole('radio', { name: /^Não(?! sei)/ }))
    await waitFor(() => expect(putBodies(fn)).toHaveLength(1))

    // The tab gets focus while the save is pending, and the reload already has the other tab's answer.
    detail = changedElsewhere('GR.CO-3-B-Q1', 'partial')
    await act(async () => { focusManager.setFocused(false); focusManager.setFocused(true) })
    await act(async () => { await new Promise((resolve) => setTimeout(resolve, 20)) })
    await act(async () => { refuse() })

    await waitFor(() => expect(screen.getByRole('radio', { name: /^Em parte/ })).toBeChecked())
    fireEvent.click(screen.getByRole('radio', { name: /^Sim/ }))
    await waitFor(() => expect(putBodies(fn)[1]).toEqual({ answer: 'yes', version: 2 }))
    act(() => { focusManager.setFocused(undefined) })
  })

  it('drops a choice queued behind a save refused as changed elsewhere, instead of sending it blind', async () => {
    let refuse = () => {}
    const fn = vi.fn(async (path: string, init?: RequestInit) => {
      if (path === assessmentPath(ASSESSMENT_ID) && !init?.method) return assessmentDetail()
      return new Promise((_, reject) => {
        refuse = () => reject(new ApiError(409, path, undefined, { code: 'ANSWER_CHANGED', detail: 'Alterada.' }))
      })
    }) as unknown as PluginHost['api'] & ReturnType<typeof vi.fn>
    renderAt(questionUrl(ASSESSMENT_ID, 'GR.CO-3-B-Q1'), { host: { api: fn } })
    fireEvent.click(await screen.findByRole('radio', { name: /^Não(?! sei)/ }))
    await waitFor(() => expect(putBodies(fn)).toHaveLength(1))
    fireEvent.click(screen.getByRole('radio', { name: /^Em parte/ }))

    await act(async () => { refuse() })

    await waitFor(() => expect(screen.getByRole('radio', { name: /^Sim/ })).toBeChecked())
    expect(putBodies(fn)).toHaveLength(1)
  })

  it('shows an answer changed elsewhere when the tab gets focus again', async () => {
    let detail = assessmentDetail()
    const fn = vi.fn(async (path: string, init?: RequestInit) => {
      if (path === assessmentPath(ASSESSMENT_ID) && !init?.method) return detail
      throw new Error(`unexpected API call: ${init?.method ?? 'GET'} ${path}`)
    }) as unknown as PluginHost['api'] & ReturnType<typeof vi.fn>
    renderAt(questionUrl(ASSESSMENT_ID, 'GR.CO-3-B-Q1'), { host: { api: fn } })
    expect(await screen.findByRole('radio', { name: /^Sim/ })).toBeChecked()

    detail = changedElsewhere('GR.CO-3-B-Q1', 'no')
    act(() => { focusManager.setFocused(false); focusManager.setFocused(true) })

    await waitFor(() => expect(screen.getByRole('radio', { name: /^Não(?! sei)/ })).toBeChecked())
    act(() => { focusManager.setFocused(undefined) })
  })

  it('shows an answer changed elsewhere when the window gets focus back (windows side by side)', async () => {
    let detail = assessmentDetail()
    const fn = vi.fn(async (path: string, init?: RequestInit) => {
      if (path === assessmentPath(ASSESSMENT_ID) && !init?.method) return detail
      throw new Error(`unexpected API call: ${init?.method ?? 'GET'} ${path}`)
    }) as unknown as PluginHost['api'] & ReturnType<typeof vi.fn>
    renderAt(questionUrl(ASSESSMENT_ID, 'GR.CO-3-B-Q1'), { host: { api: fn } })
    expect(await screen.findByRole('radio', { name: /^Sim/ })).toBeChecked()

    // Both windows stay visible: only the window's focus event says the person is back.
    detail = changedElsewhere('GR.CO-3-B-Q1', 'no')
    act(() => { window.dispatchEvent(new Event('focus')) })

    await waitFor(() => expect(screen.getByRole('radio', { name: /^Não(?! sei)/ })).toBeChecked())
  })

  it('reads the assessment once when the tab becomes visible and the window gets focus together', async () => {
    let pending = false
    let release = () => {}
    const fn = vi.fn(async (path: string, init?: RequestInit) => {
      if (path === assessmentPath(ASSESSMENT_ID) && !init?.method) {
        if (!pending) return assessmentDetail()
        return new Promise((resolve) => { release = () => resolve(changedElsewhere('GR.CO-3-B-Q1', 'no')) })
      }
      throw new Error(`unexpected API call: ${init?.method ?? 'GET'} ${path}`)
    }) as unknown as PluginHost['api'] & ReturnType<typeof vi.fn>
    renderAt(questionUrl(ASSESSMENT_ID, 'GR.CO-3-B-Q1'), { host: { api: fn } })
    expect(await screen.findByRole('radio', { name: /^Sim/ })).toBeChecked()
    const before = detailGets(fn)

    // Switching tabs: visibilitychange first (TanStack's own read starts), then the window's focus, which must join it.
    pending = true
    await act(async () => { focusManager.setFocused(false); focusManager.setFocused(true) })
    await waitFor(() => expect(detailGets(fn)).toBe(before + 1))
    act(() => { window.dispatchEvent(new Event('focus')) })
    await act(async () => { await new Promise((resolve) => setTimeout(resolve, 20)) })
    expect(detailGets(fn)).toBe(before + 1)

    await act(async () => { release() })
    await waitFor(() => expect(screen.getByRole('radio', { name: /^Não(?! sei)/ })).toBeChecked())
    act(() => { focusManager.setFocused(undefined) })
  })

  it('moves through every question in order, across sections, and ends at the overview', async () => {
    const { router } = renderAt(questionUrl(ASSESSMENT_ID, 'GR.CO-3-B-Q2'), { host: { api: api() } })

    fireEvent.click(await screen.findByRole('button', { name: 'Seguinte' }))
    await waitFor(() => expect(router.state.location.pathname).toBe(questionUrl(ASSESSMENT_ID, 'ID.GA-1-B-Q1')))

    fireEvent.click(await screen.findByRole('button', { name: 'Anterior' }))
    await waitFor(() => expect(router.state.location.pathname).toBe(questionUrl(ASSESSMENT_ID, 'GR.CO-3-B-Q2')))

    await act(async () => { await router.navigate(questionUrl(ASSESSMENT_ID, 'PR.GA-3-B-Q1')) })
    fireEvent.click(await screen.findByRole('button', { name: 'Terminar' }))
    await waitFor(() => expect(router.state.location.pathname).toBe(BASE))
  })

  it('has no previous question on the first one', async () => {
    renderAt(questionUrl(ASSESSMENT_ID, 'GR.CO-3-B-Q1'), { host: { api: api() } })

    expect(await screen.findByRole('button', { name: 'Anterior' })).toBeDisabled()
  })

  it('"Guardar e continuar depois" goes back to the overview', async () => {
    const { router } = renderAt(questionUrl(ASSESSMENT_ID, 'GR.CO-3-B-Q2'), { host: { api: api() } })

    fireEvent.click(await screen.findByRole('button', { name: 'Guardar e continuar depois' }))

    await waitFor(() => expect(router.state.location.pathname).toBe(BASE))
    expect(await screen.findByText('Progresso guardado. Pode continuar quando quiser.')).toBeInTheDocument()
  })

  it('"Guardar e continuar depois" says the last answer was not saved when its save failed', async () => {
    const fn = vi.fn(async (path: string, init?: RequestInit) => {
      if (path === assessmentPath(ASSESSMENT_ID) && !init?.method) return assessmentDetail()
      throw new ApiError(500, path)
    }) as unknown as PluginHost['api'] & ReturnType<typeof vi.fn>
    const { router } = renderAt(questionUrl(ASSESSMENT_ID, 'GR.CO-3-B-Q1'), { host: { api: fn } })
    const no = await screen.findByRole('radio', { name: /^Não(?! sei)/ })
    fireEvent.click(no)
    // The failed save puts the choice back and frees the buttons.
    await waitFor(() => expect(no).not.toBeChecked())
    await waitFor(() => expect(screen.getByRole('button', { name: 'Guardar e continuar depois' })).toBeEnabled())

    fireEvent.click(screen.getByRole('button', { name: 'Guardar e continuar depois' }))

    await waitFor(() => expect(router.state.location.pathname).toBe(BASE))
    expect(await screen.findByText('A última resposta não ficou guardada. As outras estão guardadas.')).toBeInTheDocument()
    expect(screen.queryByText('Progresso guardado. Pode continuar quando quiser.')).not.toBeInTheDocument()
  })

  it('only shows the answer once the assessment is submitted', async () => {
    renderAt(questionUrl(ASSESSMENT_ID, 'GR.CO-3-B-Q1'), { host: { api: api(assessmentDetail({ status: 'submitted' })) } })

    expect(await screen.findByText('Sim')).toBeInTheDocument()
    expect(screen.queryByRole('radio')).not.toBeInTheDocument()
    expect(screen.queryByRole('button', { name: 'Guardar e continuar depois' })).not.toBeInTheDocument()
  })

  it('says when the question is not in the assessment', async () => {
    renderAt(questionUrl(ASSESSMENT_ID, 'XX-Q9'), { host: { api: api() } })

    expect(await screen.findByRole('heading', { level: 1, name: 'Pergunta não encontrada' })).toBeInTheDocument()
  })

  it('fails the load, with a retry, when a question comes without its version, instead of breaking the page (as#38)', async () => {
    const detail = assessmentDetail()
    const broken = { ...detail, controls: detail.controls.map((c) => ({ ...c, questions: c.questions.map(withoutVersion) })) }
    renderAt(questionUrl(ASSESSMENT_ID, 'GR.CO-3-B-Q1'), { host: { api: api(broken) } })

    expect(await screen.findByRole('button', { name: 'Tentar de novo' })).toBeInTheDocument()
    expect(screen.queryByRole('radio')).not.toBeInTheDocument()
  })

  it('counts a save answered without a version as saved, and reloads the assessment for it (as#38)', async () => {
    const fn = api(assessmentDetail(), async (id, a) => withoutVersion(saved(id, a)))
    renderAt(questionUrl(ASSESSMENT_ID, 'GR.CO-3-B-Q2'), { host: { api: fn } })

    fireEvent.click(await screen.findByRole('radio', { name: /^Em parte/ }))

    expect(await screen.findByText(/Resposta guardada às 15:44/)).toBeInTheDocument()
    expect(screen.queryByText(/Ocorreu um erro inesperado/)).not.toBeInTheDocument()
    expect(screen.getByRole('radio', { name: /^Em parte/ })).toBeChecked()
    await waitFor(() => expect(detailGets(fn)).toBe(2))
  })

  it('shows an error with a retry when the assessment does not load', async () => {
    const fn = vi.fn()
      .mockRejectedValueOnce(new ApiError(500, assessmentPath(ASSESSMENT_ID)))
      .mockResolvedValueOnce(assessmentDetail()) as unknown as PluginHost['api']
    renderAt(questionUrl(ASSESSMENT_ID, 'GR.CO-3-B-Q1'), { host: { api: fn } })

    fireEvent.click(await screen.findByRole('button', { name: 'Tentar de novo' }))

    expect(await screen.findByRole('heading', { level: 1, name: 'Pergunta 1 de 2' })).toBeInTheDocument()
  })

  it('says a question was left unanswered when moving on without answering it', async () => {
    const { router } = renderAt(questionUrl(ASSESSMENT_ID, 'GR.CO-3-B-Q2'), { host: { api: api() } })

    fireEvent.click(await screen.findByRole('button', { name: 'Seguinte' }))

    expect(await screen.findByText('Pergunta deixada por responder. Pode voltar a ela na Avaliação.')).toBeInTheDocument()
    await waitFor(() => expect(router.state.location.pathname).toBe(questionUrl(ASSESSMENT_ID, 'ID.GA-1-B-Q1')))
  })

  it('says nothing when moving on from an answered question', async () => {
    const { router } = renderAt(questionUrl(ASSESSMENT_ID, 'GR.CO-3-B-Q1'), { host: { api: api() } })

    fireEvent.click(await screen.findByRole('button', { name: 'Seguinte' }))

    await waitFor(() => expect(router.state.location.pathname).toBe(questionUrl(ASSESSMENT_ID, 'GR.CO-3-B-Q2')))
    expect(screen.queryByText(/Pergunta deixada por responder/)).not.toBeInTheDocument()
  })

  it('says nothing when moving through a submitted assessment', async () => {
    const submitted = { ...assessmentDetail(), status: 'evaluated' as const }
    const { router } = renderAt(questionUrl(ASSESSMENT_ID, 'GR.CO-3-B-Q2'), { host: { api: api(submitted) } })

    fireEvent.click(await screen.findByRole('button', { name: 'Seguinte' }))

    await waitFor(() => expect(router.state.location.pathname).toBe(questionUrl(ASSESSMENT_ID, 'ID.GA-1-B-Q1')))
    expect(screen.queryByText(/Pergunta deixada por responder/)).not.toBeInTheDocument()
  })
})
