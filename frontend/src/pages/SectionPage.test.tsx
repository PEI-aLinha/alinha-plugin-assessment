import { act, fireEvent, screen, waitFor, within } from '@testing-library/react'
import { describe, expect, it, vi } from 'vitest'
import { ApiError, type PluginHost } from '@alinha/plugin-sdk'
import { assessmentPath } from '../api'
import { ASSESSMENT_ID, assessmentDetail } from '../test/fixtures'
import { BASE, questionUrl, renderAt, sectionUrl } from '../test/renderWithHost'

const api = (detail = assessmentDetail()) =>
  vi.fn(async (path: string) => {
    if (path === assessmentPath(ASSESSMENT_ID)) return detail
    throw new Error(`unexpected API call: ${path}`)
  }) as unknown as PluginHost['api']

const questions = () => within(screen.getByRole('list', { name: /Perguntas de Governação/ })).getAllByRole('listitem')

describe('SectionPage', () => {
  it('lists every question of the section with its answer or "Por responder" (as#34)', async () => {
    renderAt(sectionUrl(ASSESSMENT_ID, 'GR'), { host: { api: api() } })

    expect(await screen.findByRole('heading', { level: 1, name: 'Governação' })).toBeInTheDocument()
    expect(screen.getByText('1 de 2 perguntas respondidas')).toBeInTheDocument()
    const [first, second] = questions()
    expect(first).toHaveTextContent('Pergunta 1')
    expect(first).toHaveTextContent('A empresa sabe que leis e regulamentos de cibersegurança tem de cumprir?')
    expect(within(first).getByText('Sim')).toBeInTheDocument()
    expect(within(second).getByText('Por responder')).toBeInTheDocument()
    expect(screen.getByRole('progressbar', { name: 'Progresso de Governação' })).toHaveAttribute('aria-valuenow', '1')
  })

  it('opens a question from its link', async () => {
    const { router } = renderAt(sectionUrl(ASSESSMENT_ID, 'GR'), { host: { api: api() } })

    fireEvent.click(await screen.findByRole('link', { name: /Esses requisitos estão registados por escrito\?/ }))

    await waitFor(() => expect(router.state.location.pathname).toBe(questionUrl(ASSESSMENT_ID, 'GR.CO-3-B-Q2')))
  })

  it('puts the focus back on the question it came from', async () => {
    const { router } = renderAt(sectionUrl(ASSESSMENT_ID, 'GR'), { host: { api: api() } })
    fireEvent.click(await screen.findByRole('link', { name: /Esses requisitos/ }))
    await screen.findByRole('heading', { level: 1, name: /Pergunta 2 de 2/ })

    fireEvent.click(screen.getByRole('link', { name: /Governação/ }))

    await waitFor(() => expect(router.state.location.pathname).toBe(sectionUrl(ASSESSMENT_ID, 'GR')))
    await waitFor(() => expect(screen.getByRole('link', { name: /Esses requisitos/ })).toHaveFocus())
  })

  it('goes back to the overview', async () => {
    const { router } = renderAt(sectionUrl(ASSESSMENT_ID, 'ID'), { host: { api: api() } })

    fireEvent.click(await screen.findByRole('link', { name: /Avaliação/ }))

    await waitFor(() => expect(router.state.location.pathname).toBe(BASE))
  })

  it('says when the section is not in the assessment', async () => {
    renderAt(sectionUrl(ASSESSMENT_ID, 'XX'), { host: { api: api() } })

    expect(await screen.findByRole('heading', { level: 1, name: 'Secção não encontrada' })).toBeInTheDocument()
  })

  it('shows an error with a retry when the assessment does not load', async () => {
    const failing = vi.fn().mockRejectedValue(new ApiError(500, assessmentPath(ASSESSMENT_ID))) as unknown as PluginHost['api']
    renderAt(sectionUrl(ASSESSMENT_ID, 'GR'), { host: { api: failing } })

    expect(await screen.findByRole('button', { name: 'Tentar de novo' })).toBeInTheDocument()
    await act(async () => {})
  })
})

describe('SectionPage AI questions', () => {
  const reply = { id: 'c1', messages: [{ role: 'assistant', text: 'Resposta da IA.', sources: [], organizationSources: [], notAnswered: false, heldForReview: false, createdAt: '2026-12-14T10:00:00Z' }] }
  const withAssistant = () => {
    const base = api()
    return vi.fn(async (path: string, init?: RequestInit) => {
      if (path === '/assistant/conversations' && init?.method === 'POST') return { id: 'c1', messages: [] }
      if (path === '/assistant/conversations/c1/messages') return reply
      return base(path)
    }) as unknown as PluginHost['api'] & ReturnType<typeof vi.fn>
  }

  it('sends the question clicked to the assistant', async () => {
    const api = withAssistant()
    renderAt(sectionUrl(ASSESSMENT_ID, 'GR'), { host: { api } })

    fireEvent.click(await screen.findByRole('button', { name: 'Explicar esta secção' }))

    expect(await screen.findByText('Resposta da IA.')).toBeInTheDocument()
    const [, init] = api.mock.calls.find(([path]) => path === '/assistant/conversations/c1/messages')!
    expect(JSON.parse((init as RequestInit).body as string).text).toMatch(/«Governação»/)
  })

  it('does not offer it to someone who may not use the assistant', async () => {
    renderAt(sectionUrl(ASSESSMENT_ID, 'GR'), { host: { api: withAssistant(), can: (resource) => resource !== 'conversation' } })

    await screen.findByRole('heading', { level: 1, name: 'Governação' })
    expect(screen.queryByRole('button', { name: 'Explicar esta secção' })).toBeNull()
  })
})
