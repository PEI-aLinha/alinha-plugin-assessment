import { screen, within } from '@testing-library/react'
import { describe, expect, it, vi } from 'vitest'
import type { PluginHost } from '@alinha/plugin-sdk'
import { assessmentPath, type AnswerValue, type QuestionVerification } from '../api'
import { ASSESSMENT_ID, assessmentDetail } from '../test/fixtures'
import { questionUrl, renderAt, sectionUrl } from '../test/renderWithHost'

const QUESTION = 'GR.CO-3-B-Q1'

const verification = (overrides: Partial<QuestionVerification> = {}): QuestionVerification => ({
  status: 'verified',
  conflict: false,
  evidence: [{ provider: 'code-repository', outcome: 'satisfied', strength: 'technically-verified', collectedAt: '2026-12-07T09:00:00Z' }],
  ...overrides,
})

/** The fixture with the first question (answered "Sim") carrying [v], and that answer replaced by [answer] if given. */
function api(v: QuestionVerification, answer: AnswerValue | null = 'yes') {
  const detail = assessmentDetail()
  detail.controls[0].questions[0] = { ...detail.controls[0].questions[0], answer, verification: v }
  return vi.fn(async (path: string) => {
    if (path === assessmentPath(ASSESSMENT_ID)) return detail
    throw new Error(`unexpected API call: ${path}`)
  }) as unknown as PluginHost['api']
}

const failed = verification({
  status: 'not-satisfied',
  conflict: true,
  evidence: [{ provider: 'code-repository', outcome: 'not-satisfied', strength: 'technically-verified', collectedAt: '2026-12-07T09:00:00Z' }],
})

describe('Provider evidence on a question (assessment#10)', () => {
  it('says the question was technically verified, and by what', async () => {
    renderAt(questionUrl(ASSESSMENT_ID, QUESTION), { host: { api: api(verification()) } })

    expect(await screen.findByText(/Verificado tecnicamente \(repositório de código a /)).toBeInTheDocument()
    // The answer stays the person's.
    expect(screen.getByRole('radio', { name: /Sim/ })).toBeChecked()
  })

  it('shows the conflict when the answer is "Sim" and a check failed', async () => {
    renderAt(questionUrl(ASSESSMENT_ID, QUESTION), { host: { api: api(failed) } })

    expect(await screen.findByText(/A resposta é «Sim», mas a verificação automática/)).toBeInTheDocument()
  })

  it('says a check failed, without a conflict, when the answer is not "Sim"', async () => {
    renderAt(questionUrl(ASSESSMENT_ID, QUESTION), { host: { api: api(failed, 'no') } })

    expect(await screen.findByText(/encontrou um problema nesta prática/)).toBeInTheDocument()
    expect(screen.queryByText(/A resposta é «Sim»/)).not.toBeInTheDocument()
  })

  it('names only the provider whose check failed, not one that passed', async () => {
    const mixed = verification({
      status: 'not-satisfied',
      conflict: true,
      evidence: [
        { provider: 'code-repository', outcome: 'satisfied', strength: 'technically-verified', collectedAt: '2026-12-07T09:00:00Z' },
        { provider: 'external-surface', outcome: 'not-satisfied', strength: 'technically-verified', collectedAt: '2026-12-07T09:00:00Z' },
      ],
    })
    renderAt(questionUrl(ASSESSMENT_ID, QUESTION), { host: { api: api(mixed) } })

    const note = await screen.findByText(/A resposta é «Sim», mas a verificação automática/)
    expect(note).toHaveTextContent('análise do site e domínio')
    expect(note).not.toHaveTextContent('repositório de código')
  })

  it('names only the technical results when the question is verified', async () => {
    const both = verification({
      evidence: [
        { provider: 'code-repository', outcome: 'satisfied', strength: 'technically-verified', collectedAt: '2026-12-07T09:00:00Z' },
        { provider: 'external-surface', outcome: 'satisfied', strength: 'self-reported', collectedAt: '2026-12-07T09:00:00Z' },
      ],
    })
    renderAt(questionUrl(ASSESSMENT_ID, QUESTION), { host: { api: api(both) } })

    const note = await screen.findByText(/Verificado tecnicamente/)
    expect(note).toHaveTextContent('repositório de código')
    expect(note).not.toHaveTextContent('análise do site e domínio')
  })

  it('says nothing without evidence', async () => {
    renderAt(questionUrl(ASSESSMENT_ID, 'GR.CO-3-B-Q2'), { host: { api: api(verification()) } })

    await screen.findByRole('heading', { level: 1, name: /Pergunta 2 de 2/ })
    expect(screen.queryByText(/Verificado tecnicamente/)).not.toBeInTheDocument()
  })

  it('marks verified and conflicting questions in the section list', async () => {
    const { unmount } = renderAt(sectionUrl(ASSESSMENT_ID, 'GR'), { host: { api: api(verification()) } })
    const [first, second] = within(await screen.findByRole('list', { name: /Perguntas de Governação/ })).getAllByRole('listitem')
    expect(within(first).getByText('Verificada')).toBeInTheDocument()
    expect(within(second).queryByText('Verificada')).not.toBeInTheDocument()
    unmount()

    renderAt(sectionUrl(ASSESSMENT_ID, 'GR'), { host: { api: api(failed) } })
    const [conflicting] = within(await screen.findByRole('list', { name: /Perguntas de Governação/ })).getAllByRole('listitem')
    expect(within(conflicting).getByText('Em conflito')).toBeInTheDocument()
  })
})
