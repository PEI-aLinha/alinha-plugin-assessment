import { act, fireEvent, screen, waitFor } from '@testing-library/react'
import { describe, expect, it, vi } from 'vitest'
import { ApiError, type PluginHost } from '@alinha/plugin-sdk'
import { assignedAnswerPath, assignedQuestionPath, type AnswerValue, type AssignedQuestion, type SavedAnswer } from '../api'
import { ASSESSMENT_ID, withoutVersion } from '../test/fixtures'
import plugin from '../index'
import { questionUrl, renderAt, TASKS } from '../test/renderWithHost'

const QUESTION_ID = 'PR.GA-3-B-Q1'

const assigned = (overrides: Partial<AssignedQuestion> = {}): AssignedQuestion => ({
  assessmentId: ASSESSMENT_ID,
  framework: 'nis2-qnrcs',
  catalogueTitle: 'NIS2 — Regime Jurídico da Cibersegurança',
  status: 'draft',
  control: { id: 'PR.GA-3-B', title: 'Autenticação multifator', technical: true },
  question: {
    id: QUESTION_ID,
    text: 'Os acessos remotos pedem um segundo fator, além da palavra-passe?',
    explanation: `Explicação de ${QUESTION_ID}.`,
    example: `Exemplo de ${QUESTION_ID}.`,
    options: ['yes', 'partial', 'no', 'unknown'],
    answer: null,
    answeredAt: null,
    version: 0,
  },
  ...overrides,
})

/** An analyst holds only `assessment:answer-assigned`. */
const analystCan: PluginHost['can'] = (resource, action) => resource === 'assessment' && action === 'answer-assigned'

function api(question: AssignedQuestion | Error = assigned()) {
  return vi.fn(async (path: string, init?: RequestInit) => {
    if (path === assignedQuestionPath(ASSESSMENT_ID, QUESTION_ID) && !init?.method) {
      if (question instanceof Error) throw question
      return question
    }
    if (path === assignedAnswerPath(ASSESSMENT_ID, QUESTION_ID) && init?.method === 'PUT') {
      const { answer } = JSON.parse(init.body as string) as { answer: AnswerValue }
      return { questionId: QUESTION_ID, answer, answeredAt: '2026-11-22T15:44:00Z', version: 1, progress: { answered: 2, total: 5 } } satisfies SavedAnswer
    }
    throw new Error(`unexpected API call: ${init?.method ?? 'GET'} ${path}`)
  }) as unknown as PluginHost['api'] & ReturnType<typeof vi.fn>
}

const analyst = (fn: PluginHost['api']) => ({ host: { api: fn, can: analystCan } })

describe('QuestionPage for an analyst (a delegated question)', () => {
  it('shows only the delegated question, never the whole assessment', async () => {
    const fn = api()
    renderAt(questionUrl(ASSESSMENT_ID, QUESTION_ID), analyst(fn))

    expect(await screen.findByRole('heading', { name: 'Os acessos remotos pedem um segundo fator, além da palavra-passe?' })).toBeInTheDocument()
    expect(screen.getByRole('heading', { level: 1, name: 'Pergunta atribuída' })).toBeInTheDocument()
    expect(screen.getByText('Autenticação multifator')).toBeInTheDocument()
    expect(screen.getByText('Pergunta técnica')).toBeInTheDocument()
    expect(screen.getByText(`Explicação de ${QUESTION_ID}.`)).toBeInTheDocument()
    expect(screen.queryByRole('progressbar')).not.toBeInTheDocument()
    expect(screen.queryByRole('button', { name: /Seguinte/ })).not.toBeInTheDocument()
    expect(fn.mock.calls.map(([path]) => path)).toEqual([assignedQuestionPath(ASSESSMENT_ID, QUESTION_ID)])
  })

  it('shows the analyst what a provider found about the question (assessment#10)', async () => {
    const contradicted = assigned()
    contradicted.question = {
      ...contradicted.question,
      answer: 'yes',
      version: 1,
      verification: {
        status: 'not-satisfied',
        conflict: true,
        evidence: [{ provider: 'code-repository', outcome: 'not-satisfied', strength: 'technically-verified', collectedAt: '2026-12-07T09:00:00Z' }],
      },
    }
    renderAt(questionUrl(ASSESSMENT_ID, QUESTION_ID), analyst(api(contradicted)))

    expect(await screen.findByText(/A resposta é «Sim», mas a verificação automática \(repositório de código/)).toBeInTheDocument()
  })

  it('saves the answer through the delegated-question endpoint', async () => {
    const fn = api()
    renderAt(questionUrl(ASSESSMENT_ID, QUESTION_ID), analyst(fn))

    fireEvent.click(await screen.findByRole('radio', { name: /^Em parte/ }))

    expect(await screen.findByText(/Resposta guardada às 15:44/)).toBeInTheDocument()
    const puts = fn.mock.calls.filter(([, init]) => (init as RequestInit | undefined)?.method === 'PUT')
    expect(puts.map(([path, init]) => [path, JSON.parse((init as RequestInit).body as string)]))
      .toEqual([[assignedAnswerPath(ASSESSMENT_ID, QUESTION_ID), { answer: 'partial', version: 0 }]])
  })

  it('explains the delegated question with AI, grounded on its control', async () => {
    const base = api()
    const fn = vi.fn(async (path: string, init?: RequestInit) => path === '/ai/assistant/ask'
      ? { text: 'Pede um segundo fator.', sources: [], notAnswered: false, aiGenerated: true, generatedAt: '2026-12-02T10:00:00Z', consultantEmail: null }
      : base(path, init))
    const can: PluginHost['can'] = (resource, action) => analystCan(resource, action) || (resource === 'assistant' && action === 'ask')
    renderAt(questionUrl(ASSESSMENT_ID, QUESTION_ID), { host: { api: fn as unknown as PluginHost['api'], can } })

    fireEvent.click(await screen.findByRole('button', { name: 'Explicar com IA' }))

    expect(await screen.findByText('Pede um segundo fator.')).toBeInTheDocument()
    const [, init] = fn.mock.calls.find(([path]) => path === '/ai/assistant/ask')!
    expect(JSON.parse((init as RequestInit).body as string)).toMatchObject({ framework: 'nis2-qnrcs', controlId: 'PR.GA-3-B' })
  })

  it('shows the newer answer when the one on screen changed elsewhere, and who changed it', async () => {
    let current = assigned()
    const fn = vi.fn(async (path: string, init?: RequestInit) => {
      if (path === '/users/names') return { names: { u2: { name: 'Ana Costa', kind: 'person' } } }
      if (!init?.method) return current
      current = assigned({ question: { ...assigned().question, answer: 'yes', answeredAt: '2026-11-22T15:00:00Z', version: 2, answeredBy: 'u2' } })
      throw new ApiError(409, path, undefined, { code: 'ANSWER_CHANGED', detail: 'A resposta foi alterada.' })
    }) as unknown as PluginHost['api']
    renderAt(questionUrl(ASSESSMENT_ID, QUESTION_ID), analyst(fn))

    fireEvent.click(await screen.findByRole('radio', { name: /^Não$|^Não / }))

    await waitFor(() => expect(screen.getByRole('radio', { name: /^Sim/ })).toBeChecked())
    expect(await screen.findByText(/^Ana Costa alterou esta resposta às \d{2}:\d{2}\. A resposta guardada é «Sim»\.$/)).toBeInTheDocument()
  })

  it('shows an answer changed elsewhere when the window gets focus back', async () => {
    let current = assigned()
    const fn = vi.fn(async (path: string, init?: RequestInit) => {
      if (path === assignedQuestionPath(ASSESSMENT_ID, QUESTION_ID) && !init?.method) return current
      throw new Error(`unexpected API call: ${init?.method ?? 'GET'} ${path}`)
    }) as unknown as PluginHost['api']
    renderAt(questionUrl(ASSESSMENT_ID, QUESTION_ID), analyst(fn))
    expect(await screen.findByRole('radio', { name: /^Sim/ })).not.toBeChecked()

    current = assigned({ question: { ...assigned().question, answer: 'yes', answeredAt: '2026-11-22T15:00:00Z', version: 1 } })
    act(() => { window.dispatchEvent(new Event('focus')) })

    await waitFor(() => expect(screen.getByRole('radio', { name: /^Sim/ })).toBeChecked())
  })

  it('leaves for the task list with Enter', async () => {
    const { router } = renderAt(questionUrl(ASSESSMENT_ID, QUESTION_ID), analyst(api()))
    await screen.findByRole('radio', { name: /^Em parte/ })

    fireEvent.keyDown(document.body, { key: 'Enter' })

    await waitFor(() => expect(router.state.location.pathname).toBe(TASKS))
  })

  it('leaves the route open to both views, since no single permission covers them', () => {
    const route = plugin.routes.client?.find((r) => r.path === 'assessment/:assessmentId/questions/:questionId')

    expect(route?.handle).toEqual({ title: 'Avaliação' })
  })

  it('goes back to the analyst\'s tasks', async () => {
    renderAt(questionUrl(ASSESSMENT_ID, QUESTION_ID), analyst(api()))

    expect(await screen.findByRole('link', { name: /As minhas tarefas/ })).toHaveAttribute('href', '/org/comp-agueda/tasks')
  })

  it('shows the saved answer read-only once the assessment was submitted', async () => {
    renderAt(questionUrl(ASSESSMENT_ID, QUESTION_ID), analyst(api(assigned({
      status: 'evaluated',
      question: { ...assigned().question, answer: 'yes', answeredAt: '2026-11-22T10:00:00Z' },
    }))))

    expect(await screen.findByText('Sim')).toBeInTheDocument()
    expect(screen.queryByRole('radio')).not.toBeInTheDocument()
  })

  it('fails the load, with a retry, when the question comes without its version (as#38)', async () => {
    renderAt(questionUrl(ASSESSMENT_ID, QUESTION_ID), analyst(api(assigned({ question: withoutVersion(assigned().question) }))))

    expect(await screen.findByRole('button', { name: 'Tentar de novo' })).toBeInTheDocument()
    expect(screen.queryByRole('radio')).not.toBeInTheDocument()
  })

  it('says so when the question is not delegated to them', async () => {
    renderAt(questionUrl(ASSESSMENT_ID, QUESTION_ID), analyst(api(new ApiError(404, assignedQuestionPath(ASSESSMENT_ID, QUESTION_ID), undefined, {
      code: 'QUESTION_NOT_ASSIGNED', detail: 'Esta pergunta não lhe foi atribuída.',
    }))))

    expect(await screen.findByText('Esta pergunta não lhe foi atribuída.')).toBeInTheDocument()
  })
})
