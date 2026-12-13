import { fireEvent, screen, waitFor, within } from '@testing-library/react'
import { describe, expect, it, vi } from 'vitest'
import { ApiError, type PluginHost } from '@alinha/plugin-sdk'
import { ASSESSMENTS_PATH, assessmentPath, delegationsPath, submitPath, type AssessmentPage as Page } from '../api'
import { ASSESSMENT_ID, assessmentDetail, assessmentPage } from '../test/fixtures'
import { BASE, renderAt } from '../test/renderWithHost'

/** A fake `api` that answers by path (and method), like the backend would. */
function fakeApi(routes: Record<string, (init?: RequestInit) => unknown>) {
  return vi.fn(async (path: string, init?: RequestInit) => {
    const key = `${init?.method ?? 'GET'} ${path}`
    const handler = routes[key]
    if (!handler) throw new Error(`unexpected API call: ${key}`)
    return handler(init)
  }) as unknown as PluginHost['api'] & ReturnType<typeof vi.fn>
}

const empty: Page = assessmentPage([])

describe('AssessmentPage with an assessment', () => {
  const api = () => fakeApi({
    [`GET ${ASSESSMENTS_PATH}`]: () => assessmentPage(),
    [`GET ${assessmentPath(ASSESSMENT_ID)}`]: () => assessmentDetail(),
  })

  it('shows the progress, the indicative classification and each section', async () => {
    renderAt(BASE, { host: { api: api() } })

    expect(await screen.findByText('de 5 perguntas respondidas')).toBeInTheDocument()
    expect(screen.getByText('entidade importante')).toBeInTheDocument()
    expect(screen.getByText(/Classificação NIS2 indicativa/)).toBeInTheDocument()
    expect(screen.getByText(/as perguntas vão até ao nível substancial/)).toBeInTheDocument()
    // Collapsed until asked for.
    expect(screen.queryByRole('list', { name: 'Secções da avaliação' })).not.toBeInTheDocument()
    fireEvent.click(screen.getByRole('button', { name: /^Perguntas por secção/ }))
    const sections = within(screen.getByRole('list', { name: 'Secções da avaliação' })).getAllByRole('button')
    expect(sections.map((b) => b.textContent?.trim())).toEqual(['Governação 1 por responder 1/2', 'Identificar 2 por responder 0/2', 'Proteger 1 por responder 0/1'])
    expect(screen.getByText('3 secções · 5 perguntas')).toBeInTheDocument()
  })

  it('names the highest level with the label of the catalogue\'s own scale', async () => {
    const detail = assessmentDetail({ maxLevel: '3', maxScaleLevel: { id: '3', label: 'Definido' } })
    const api = fakeApi({ [`GET ${ASSESSMENTS_PATH}`]: () => assessmentPage(), [`GET ${assessmentPath(ASSESSMENT_ID)}`]: () => detail })
    renderAt(BASE, { host: { api } })

    expect(await screen.findByText(/as perguntas vão até ao nível definido/)).toBeInTheDocument()
  })

  it('says when the classification is the official one from the CNCS', async () => {
    const detail = assessmentDetail({ nis2Classification: 'essential', nis2ClassificationOfficial: true })
    const api = fakeApi({ [`GET ${ASSESSMENTS_PATH}`]: () => assessmentPage(), [`GET ${assessmentPath(ASSESSMENT_ID)}`]: () => detail })
    renderAt(BASE, { host: { api } })

    expect(await screen.findByText(/Classificação NIS2 oficial \(CNCS\)/)).toBeInTheDocument()
    expect(screen.queryByText(/indicativa/)).not.toBeInTheDocument()
    expect(screen.queryByText(/A classificação oficial é feita pelo CNCS/)).not.toBeInTheDocument()
  })

  it('continues at the first unanswered question', async () => {
    const { router } = renderAt(BASE, { host: { api: api() } })

    fireEvent.click(await screen.findByRole('link', { name: 'Continuar: responder à próxima pergunta' }))

    await waitFor(() => expect(router.state.location.pathname).toBe(`${BASE}/${ASSESSMENT_ID}/questions/GR.CO-3-B-Q2`))
  })

  it('opens a section at its first unanswered question', async () => {
    const { router } = renderAt(BASE, { host: { api: api() } })

    fireEvent.click(await screen.findByRole('button', { name: /^Perguntas por secção/ }))
    fireEvent.click(screen.getByRole('button', { name: /Proteger/ }))
    expect(screen.getByRole('progressbar', { name: 'Progresso de Proteger' })).toHaveAttribute('aria-valuenow', '0')
    expect(screen.getByRole('button', { name: /Proteger.*1 por responder/ })).toBeInTheDocument()
    fireEvent.click(screen.getByRole('link', { name: /^Responder à pergunta que falta de Proteger/ }))

    await waitFor(() => expect(router.state.location.pathname).toBe(`${BASE}/${ASSESSMENT_ID}/questions/PR.GA-3-B-Q1`))
  })

  it('says how many questions a section has left', async () => {
    const { router } = renderAt(BASE, { host: { api: api() } })

    fireEvent.click(await screen.findByRole('button', { name: /^Perguntas por secção/ }))
    fireEvent.click(screen.getByRole('button', { name: /Identificar/ }))
    fireEvent.click(screen.getByRole('link', { name: 'Responder às 2 que faltam de Identificar' }))

    await waitFor(() => expect(router.state.location.pathname).toBe(`${BASE}/${ASSESSMENT_ID}/questions/ID.GA-1-B-Q1`))
  })

  it('starts folded and, opened, expands the section in progress (as#36)', async () => {
    renderAt(BASE, { host: { api: api() } })

    expect(screen.queryByRole('list', { name: 'Secções da avaliação' })).not.toBeInTheDocument()
    fireEvent.click(await screen.findByRole('button', { name: /^Perguntas por secção/ }))

    expect(screen.getByRole('list', { name: 'Secções da avaliação' })).toBeInTheDocument()
    // Governação has one answer of two: it is the section in progress, so it is the one expanded.
    expect(screen.getByRole('button', { name: /Governação/ })).toHaveAttribute('aria-expanded', 'true')
    expect(screen.getByRole('progressbar', { name: 'Progresso de Governação' })).toBeInTheDocument()
    expect(screen.getByRole('button', { name: /Identificar/ })).toHaveAttribute('aria-expanded', 'false')
  })

  it('says what happens after the answers, with the current step first (as#36)', async () => {
    renderAt(BASE, { host: { api: api() } })

    const steps = within(await screen.findByRole('region', { name: 'Depois das suas respostas' })).getAllByRole('listitem')
    expect(steps.map((s) => s.querySelector('p')?.textContent)).toEqual([
      'Enviar a avaliação',
      'A equipa de consultoria revê as respostas e aprova o plano de ação',
      'Pôr em prática o plano de ação',
    ])
    expect(steps[0]).toHaveAttribute('aria-current', 'step')
    expect(steps[0]).toHaveTextContent('Fica disponível quando todas as perguntas tiverem resposta.')
    // Nothing is in review yet: the review step does not tell the person to wait for it.
    expect(steps[1]).not.toHaveTextContent('Não precisa de fazer nada')
    expect(screen.queryByRole('link', { name: 'Ver plano de ação' })).not.toBeInTheDocument()
  })

  it('once submitted, says the review needs nothing from the person and that they will be told', async () => {
    const api = fakeApi({
      [`GET ${ASSESSMENTS_PATH}`]: () => assessmentPage(),
      [`GET ${assessmentPath(ASSESSMENT_ID)}`]: () => assessmentDetail({ status: 'submitted' }),
    })
    renderAt(BASE, { host: { api } })

    const steps = within(await screen.findByRole('region', { name: 'Depois das suas respostas' })).getAllByRole('listitem')
    const review = steps.find((s) => s.getAttribute('aria-current') === 'step')
    expect(review).toHaveTextContent('A equipa de consultoria revê as respostas e aprova o plano de ação')
    expect(review).toHaveTextContent('Não precisa de fazer nada. Recebe um aviso quando o plano de ação estiver aprovado.')
    expect(screen.queryByRole('link', { name: 'Ver plano de ação' })).not.toBeInTheDocument()
  })

  it.each([
    ['draft', 'Em curso'],
    ['submitted', 'Submetida · em revisão pela equipa de consultoria'],
    ['evaluated', 'Submetida · em revisão pela equipa de consultoria'],
    ['validated', 'Aprovada pela equipa de consultoria'],
  ] as const)('says the status %s in plain words', async (status, label) => {
    const api = fakeApi({
      [`GET ${ASSESSMENTS_PATH}`]: () => assessmentPage(),
      [`GET ${assessmentPath(ASSESSMENT_ID)}`]: () => assessmentDetail({ status }),
    })
    renderAt(BASE, { host: { api } })

    expect(await screen.findByText(label)).toBeInTheDocument()
  })

  it('once the plan is approved, links to it as the next step (as#36)', async () => {
    const api = fakeApi({
      [`GET ${ASSESSMENTS_PATH}`]: () => assessmentPage(),
      [`GET ${assessmentPath(ASSESSMENT_ID)}`]: () => assessmentDetail({ status: 'validated' }),
    })
    renderAt(BASE, { host: { api } })

    expect(await screen.findByText('2 de 3 feitos')).toBeInTheDocument()
    expect(screen.queryByText('Fica disponível quando todas as perguntas tiverem resposta.')).not.toBeInTheDocument()
    expect(screen.queryByText(/Não precisa de fazer nada/)).not.toBeInTheDocument()
    expect(screen.queryByText(/Fica disponível quando a equipa de consultoria/)).not.toBeInTheDocument()
    expect(screen.getByRole('link', { name: 'Ver plano de ação' })).toHaveAttribute('href', '/org/comp-agueda/assessment/roadmap')
  })

  it('lists all the questions of a section on their own page (as#34)', async () => {
    const { router } = renderAt(BASE, { host: { api: api() } })

    fireEvent.click(await screen.findByRole('button', { name: /^Perguntas por secção/ }))
    fireEvent.click(screen.getByRole('button', { name: /Identificar/ }))
    fireEvent.click(screen.getByRole('link', { name: 'Ver todas as perguntas de Identificar' }))

    await waitFor(() => expect(router.state.location.pathname).toBe(`${BASE}/${ASSESSMENT_ID}/sections/ID`))
  })

  it('says when the assessment was submitted and only offers to see the answers', async () => {
    const submitted = fakeApi({
      [`GET ${ASSESSMENTS_PATH}`]: () => assessmentPage(),
      [`GET ${assessmentPath(ASSESSMENT_ID)}`]: () => assessmentDetail({ status: 'submitted' }),
    })
    renderAt(BASE, { host: { api: submitted } })

    expect(await screen.findByText('A avaliação já foi submetida. As respostas já não podem ser alteradas.')).toBeInTheDocument()
    expect(screen.getByRole('link', { name: 'Continuar: ver respostas' })).toBeInTheDocument()
  })

  it.each([
    ['submitted', 'Ver o estado dos resultados'],
    ['validated', 'Ver resultados'],
  ] as const)('once %s, links to the results page', async (status, name) => {
    const { router } = renderAt(BASE, {
      host: {
        api: fakeApi({
          [`GET ${ASSESSMENTS_PATH}`]: () => assessmentPage(),
          [`GET ${assessmentPath(ASSESSMENT_ID)}`]: () => assessmentDetail({ status }),
        }),
      },
    })

    fireEvent.click(await screen.findByRole('link', { name }))
    await waitFor(() => expect(router.state.location.pathname).toBe(`${BASE}/results`))
  })

  it('a draft has no link to the results yet', async () => {
    renderAt(BASE, {
      host: {
        api: fakeApi({
          [`GET ${ASSESSMENTS_PATH}`]: () => assessmentPage(),
          [`GET ${assessmentPath(ASSESSMENT_ID)}`]: () => assessmentDetail(),
        }),
      },
    })

    expect(await screen.findByText(/de 5 perguntas respondidas/)).toBeInTheDocument()
    expect(screen.queryByRole('link', { name: /resultados/ })).not.toBeInTheDocument()
  })

  it('shows an error with a retry when the list fails', async () => {
    const failing = vi.fn()
      .mockRejectedValueOnce(new ApiError(500, ASSESSMENTS_PATH))
      .mockResolvedValueOnce(empty) as unknown as PluginHost['api']
    renderAt(BASE, { host: { api: failing, can: (resource) => resource === 'assessment' } })

    fireEvent.click(await screen.findByRole('button', { name: 'Tentar de novo' }))

    expect(await screen.findByRole('heading', { name: 'Começar a avaliação NIS2' })).toBeInTheDocument()
  })
})

describe('AssessmentPage with no assessment yet', () => {
  it('starts the assessment with the framework only and then shows it', async () => {
    let started = false
    const api = fakeApi({
      [`GET ${ASSESSMENTS_PATH}`]: () => (started ? assessmentPage() : empty),
      [`POST ${ASSESSMENTS_PATH}`]: () => { started = true; return assessmentDetail({ progress: { answered: 0, total: 5 } }) },
      [`GET ${assessmentPath(ASSESSMENT_ID)}`]: () => assessmentDetail(),
    })
    renderAt(BASE, { host: { api } })

    fireEvent.click(await screen.findByRole('button', { name: 'Começar a avaliação' }))

    expect(await screen.findByText('de 5 perguntas respondidas')).toBeInTheDocument()
    const post = api.mock.calls.find(([, init]) => (init as RequestInit | undefined)?.method === 'POST')
    expect(JSON.parse((post?.[1] as RequestInit).body as string)).toEqual({ framework: 'nis2-qnrcs' })
  })

  it('asks for the scope questions first when they are not answered', async () => {
    const api = fakeApi({
      [`GET ${ASSESSMENTS_PATH}`]: () => empty,
      [`POST ${ASSESSMENTS_PATH}`]: () => { throw new ApiError(409, ASSESSMENTS_PATH, undefined, { code: 'SCOPE_NOT_ANSWERED' }) },
    })
    renderAt(BASE, { host: { api } })

    fireEvent.click(await screen.findByRole('button', { name: 'Começar a avaliação' }))

    expect(await screen.findByText(/responda às perguntas do âmbito regulatório/)).toBeInTheDocument()
  })

  it('explains when NIS2 does not apply by the scope answers', async () => {
    const api = fakeApi({
      [`GET ${ASSESSMENTS_PATH}`]: () => empty,
      [`POST ${ASSESSMENTS_PATH}`]: () => { throw new ApiError(422, ASSESSMENTS_PATH, undefined, { code: 'FRAMEWORK_NOT_IN_SCOPE' }) },
    })
    renderAt(BASE, { host: { api } })

    fireEvent.click(await screen.findByRole('button', { name: 'Começar a avaliação' }))

    expect(await screen.findByText(/não está abrangida pelo regime de cibersegurança/)).toBeInTheDocument()
    expect(screen.getByText(/Não é obrigada a cumpri-lo, mas recomendamos/)).toBeInTheDocument()
  })

  it('offers the essential practices outside NIS2, and starts them with that framework', async () => {
    let started = false
    const essential = assessmentDetail({ framework: 'essential-practices', catalogueTitle: 'Boas práticas essenciais de cibersegurança' })
    const api = fakeApi({
      [`GET ${ASSESSMENTS_PATH}`]: () => (started ? assessmentPage([essential]) : empty),
      [`GET ${assessmentPath(ASSESSMENT_ID)}`]: () => essential,
      [`POST ${ASSESSMENTS_PATH}`]: (init) => {
        const { framework } = JSON.parse(init?.body as string) as { framework: string }
        if (framework === 'nis2-qnrcs') throw new ApiError(422, ASSESSMENTS_PATH, undefined, { code: 'FRAMEWORK_NOT_IN_SCOPE' })
        started = true
        return essential
      },
    })
    renderAt(BASE, { host: { api } })

    fireEvent.click(await screen.findByRole('button', { name: 'Começar a avaliação' }))
    fireEvent.click(await screen.findByRole('button', { name: 'Começar as boas práticas essenciais' }))

    // The page then works on the essential practices: its own copy, and no NIS2 classification.
    expect(await screen.findByText(/A organização não está obrigada ao regime NIS2/)).toBeInTheDocument()
    expect(screen.queryByText(/Classificação NIS2/)).not.toBeInTheDocument()
    const posts = api.mock.calls.filter(([, init]) => (init as RequestInit | undefined)?.method === 'POST')
      .map(([, init]) => JSON.parse((init as RequestInit).body as string))
    expect(posts).toEqual([{ framework: 'nis2-qnrcs' }, { framework: 'essential-practices' }])
  })

  it('prefers the NIS2 assessment when the organization has both', async () => {
    const essential = assessmentDetail({ framework: 'essential-practices', id: '9e9e9e9e-0000-4000-8000-000000000001' })
    const api = fakeApi({
      [`GET ${ASSESSMENTS_PATH}`]: () => assessmentPage([essential, assessmentDetail()]),
      [`GET ${assessmentPath(ASSESSMENT_ID)}`]: () => assessmentDetail(),
    })
    renderAt(BASE, { host: { api } })

    expect(await screen.findByText(/Classificação NIS2 indicativa/)).toBeInTheDocument()
  })

  it('opens the assessment someone else already started', async () => {
    let listCalls = 0
    const api = fakeApi({
      [`GET ${ASSESSMENTS_PATH}`]: () => (++listCalls === 1 ? empty : assessmentPage()),
      [`POST ${ASSESSMENTS_PATH}`]: () => {
        throw new ApiError(409, ASSESSMENTS_PATH, undefined, { code: 'ASSESSMENT_ALREADY_OPEN', detail: 'Já existe uma avaliação aberta.' })
      },
      [`GET ${assessmentPath(ASSESSMENT_ID)}`]: () => assessmentDetail(),
    })
    renderAt(BASE, { host: { api } })

    fireEvent.click(await screen.findByRole('button', { name: 'Começar a avaliação' }))

    expect(await screen.findByText('de 5 perguntas respondidas')).toBeInTheDocument()
  })
})

describe('AssessmentPage submit', () => {
  /** Every question answered, still a draft. */
  const complete = () => {
    const detail = assessmentDetail()
    return {
      ...detail,
      progress: { answered: 5, total: 5 },
      controls: detail.controls.map((c) => ({
        ...c,
        questions: c.questions.map((q) => ({ ...q, answer: 'yes' as const, answeredAt: '2026-11-22T10:00:00Z' })),
      })),
    }
  }
  const evaluated = { ...assessmentPage().items[0], status: 'evaluated' as const, progress: { answered: 5, total: 5 } }
  const api = (submit: () => unknown = () => evaluated) => fakeApi({
    [`GET ${ASSESSMENTS_PATH}`]: () => assessmentPage([complete()]),
    [`GET ${assessmentPath(ASSESSMENT_ID)}`]: () => complete(),
    [`POST ${submitPath(ASSESSMENT_ID)}`]: submit,
  })

  it('is only offered once every question is answered', async () => {
    renderAt(BASE, { host: { api: fakeApi({
      [`GET ${ASSESSMENTS_PATH}`]: () => assessmentPage(),
      [`GET ${assessmentPath(ASSESSMENT_ID)}`]: () => assessmentDetail(),
    }) } })

    expect(await screen.findByText('de 5 perguntas respondidas')).toBeInTheDocument()
    expect(screen.queryByRole('button', { name: 'Enviar avaliação' })).not.toBeInTheDocument()
  })

  it('does not say the submit is unavailable once every question is answered', async () => {
    renderAt(BASE, { host: { api: api() } })

    expect(await screen.findByRole('button', { name: 'Enviar avaliação' })).toBeInTheDocument()
    expect(screen.queryByText('Fica disponível quando todas as perguntas tiverem resposta.')).not.toBeInTheDocument()
  })

  it('submits after a confirmation and then shows the answers as frozen', async () => {
    const calls = api()
    renderAt(BASE, { host: { api: calls } })

    fireEvent.click(await screen.findByRole('button', { name: 'Enviar avaliação' }))
    const dialog = screen.getByRole('dialog', { name: 'Enviar a avaliação?' })
    expect(within(dialog).getByText(/as respostas ficam fechadas/)).toBeInTheDocument()
    fireEvent.click(within(dialog).getByRole('button', { name: 'Enviar' }))

    expect(await screen.findByText('Avaliação enviada. A equipa de consultoria vai rever os resultados.')).toBeInTheDocument()
    expect(await screen.findByText('A avaliação já foi submetida. As respostas já não podem ser alteradas.')).toBeInTheDocument()
    expect(screen.queryByRole('button', { name: 'Enviar avaliação' })).not.toBeInTheDocument()
    expect(calls).toHaveBeenCalledWith(submitPath(ASSESSMENT_ID), expect.objectContaining({ method: 'POST' }))
  })

  it('does nothing when the confirmation is cancelled', async () => {
    const calls = api()
    renderAt(BASE, { host: { api: calls } })

    fireEvent.click(await screen.findByRole('button', { name: 'Enviar avaliação' }))
    fireEvent.click(within(screen.getByRole('dialog')).getByRole('button', { name: 'Cancelar' }))

    await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument())
    expect(calls).not.toHaveBeenCalledWith(submitPath(ASSESSMENT_ID), expect.anything())
  })

  it('shows the reason when the submit fails', async () => {
    const failing = api(() => {
      throw new ApiError(422, submitPath(ASSESSMENT_ID), undefined, {
        code: 'ASSESSMENT_INCOMPLETE', detail: 'Ainda há perguntas por responder.',
      })
    })
    renderAt(BASE, { host: { api: failing } })

    fireEvent.click(await screen.findByRole('button', { name: 'Enviar avaliação' }))
    fireEvent.click(within(screen.getByRole('dialog')).getByRole('button', { name: 'Enviar' }))

    // The reason stays in the dialog, next to the button that failed (as#36).
    const dialog = screen.getByRole('dialog', { name: 'Enviar a avaliação?' })
    expect(await within(dialog).findByRole('alert')).toHaveTextContent('Ainda há perguntas por responder.')
    fireEvent.click(within(dialog).getByRole('button', { name: 'Cancelar' }))
    expect(await screen.findByRole('button', { name: 'Enviar avaliação' })).toBeInTheDocument()
  })

  it('reloads the assessment when the submit fails, so an assessment submitted elsewhere shows as frozen', async () => {
    let status: 'draft' | 'evaluated' = 'draft'
    const calls = fakeApi({
      [`GET ${ASSESSMENTS_PATH}`]: () => assessmentPage([complete()]),
      [`GET ${assessmentPath(ASSESSMENT_ID)}`]: () => ({ ...complete(), status }),
      [`POST ${submitPath(ASSESSMENT_ID)}`]: () => {
        status = 'evaluated'
        throw new ApiError(409, submitPath(ASSESSMENT_ID), undefined, {
          code: 'ASSESSMENT_NOT_EDITABLE', detail: 'A avaliação já foi submetida.',
        })
      },
    })
    renderAt(BASE, { host: { api: calls } })

    fireEvent.click(await screen.findByRole('button', { name: 'Enviar avaliação' }))
    fireEvent.click(within(screen.getByRole('dialog')).getByRole('button', { name: 'Enviar' }))

    expect(await screen.findByText('A avaliação já foi submetida. As respostas já não podem ser alteradas.')).toBeInTheDocument()
    expect(screen.queryByRole('button', { name: 'Enviar avaliação' })).not.toBeInTheDocument()
    // The card and its dialog are gone with the reload: the reason must outlive them in a toast.
    expect(screen.queryByRole('dialog')).not.toBeInTheDocument()
    expect(screen.getByText('A avaliação já foi submetida.')).toBeInTheDocument()
  })

  it('tells someone who cannot submit who does it', async () => {
    renderAt(BASE, { host: { api: api(), can: (resource, action) => !(resource === 'assessment' && action === 'submit') } })

    expect(await screen.findByText(/A pessoa responsável pela organização pode agora enviar a avaliação/)).toBeInTheDocument()
    expect(screen.queryByRole('button', { name: 'Enviar avaliação' })).not.toBeInTheDocument()
  })
})

describe('AssessmentPage reached from the team page to delegate', () => {
  const HINT = /Abra uma secção e escolha «Ver todas as perguntas»/
  const api = (detail = assessmentDetail()) => fakeApi({
    [`GET ${ASSESSMENTS_PATH}`]: () => assessmentPage([detail]),
    [`GET ${assessmentPath(ASSESSMENT_ID)}`]: () => detail,
    [`GET ${delegationsPath(ASSESSMENT_ID)}`]: () => [],
  })

  it('opens the sections and says how to pick the questions', async () => {
    renderAt(`${BASE}?delegate=1`, { host: { api: api() } })

    expect(await screen.findByText(HINT)).toBeInTheDocument()
    expect(screen.getByRole('list', { name: 'Secções da avaliação' })).toBeInTheDocument()
  })

  it('says there is nothing to delegate when every question is answered', async () => {
    const detail = assessmentDetail()
    const answered = { ...detail, controls: detail.controls.map((c) => ({ ...c, questions: c.questions.map((q) => ({ ...q, answer: 'yes' as const, version: 1 })) })) }
    renderAt(`${BASE}?delegate=1`, { host: { api: api(answered) } })

    expect(await screen.findByText('Não há perguntas por responder para delegar.')).toBeInTheDocument()
    expect(screen.queryByText(HINT)).not.toBeInTheDocument()
  })

  it('ignores the request without `assessment:delegate`', async () => {
    renderAt(`${BASE}?delegate=1`, { host: { api: api(), can: (_r: string, action?: string) => action !== 'delegate' } })

    await screen.findByText('de 5 perguntas respondidas')
    expect(screen.queryByText(HINT)).not.toBeInTheDocument()
    expect(screen.queryByRole('list', { name: 'Secções da avaliação' })).not.toBeInTheDocument()
  })
})

describe('AssessmentPage AI questions', () => {
  const reply = { id: 'c1', messages: [{ role: 'assistant', text: 'Resposta da IA.', sources: [], organizationSources: [], notAnswered: false, heldForReview: false, createdAt: '2026-12-14T10:00:00Z' }] }
  const withAssistant = () => {
    const base = fakeApi({
      [`GET ${ASSESSMENTS_PATH}`]: () => assessmentPage(),
      [`GET ${assessmentPath(ASSESSMENT_ID)}`]: () => assessmentDetail(),
    })
    return vi.fn(async (path: string, init?: RequestInit) => {
      if (path === '/assistant/conversations' && init?.method === 'POST') return { id: 'c1', messages: [] }
      if (path === '/assistant/conversations/c1/messages') return reply
      return base(path, init)
    }) as unknown as PluginHost['api'] & ReturnType<typeof vi.fn>
  }

  it('sends the question clicked to the assistant', async () => {
    const api = withAssistant()
    renderAt(BASE, { host: { api } })

    fireEvent.click(await screen.findByRole('button', { name: 'Por onde começar?' }))

    expect(await screen.findByText('Resposta da IA.')).toBeInTheDocument()
    const [, init] = api.mock.calls.find(([path]) => path === '/assistant/conversations/c1/messages')!
    expect(JSON.parse((init as RequestInit).body as string).text).toMatch(/por que parte devo continuar/)
  })

  it('does not offer it to someone who may not use the assistant', async () => {
    renderAt(BASE, { host: { api: withAssistant(), can: (resource) => resource !== 'conversation' } })

    await screen.findByText('de 5 perguntas respondidas')
    expect(screen.queryByRole('button', { name: 'Por onde começar?' })).toBeNull()
  })
})
