import { fireEvent, screen } from '@testing-library/react'
import { describe, expect, it, vi } from 'vitest'
import { ApiError, type PluginHost } from '@alinha/plugin-sdk'
import { ASSESSMENT_ID } from '../test/fixtures'
import { NOTE_MAX_LENGTH, validatePath, type Roadmap } from '../roadmap'
import { REVIEW_URL, renderAt } from '../test/renderWithHost'
import { ASSESSMENTS_PATH } from '../api'
import { assessmentDetail, assessmentPage, assessmentResults, aiSuggestionsReady } from '../test/fixtures'

const roadmap = (actions: unknown[] = []) =>
  ({ id: 'rm', assessmentId: ASSESSMENT_ID, framework: 'nis2-qnrcs', generatedAt: '2026-12-07T10:00:00Z', validated: false, actions }) as unknown as Roadmap

// The card is part of the review page: render that, with the validation answering as the test says.
function review(validate: () => unknown, actions: unknown[] = []) {
  const detail = assessmentDetail({ status: 'evaluated' })
  const api = vi.fn(async (path: string) => {
    if (path === ASSESSMENTS_PATH) return assessmentPage([detail])
    if (path === validatePath(ASSESSMENT_ID)) return validate()
    if (path === '/assessment/roadmap') return roadmap(actions)
    if (path.endsWith('/ai-suggestions')) return aiSuggestionsReady
    if (path.endsWith('/results')) return assessmentResults()
    if (path.endsWith('/active-handoff')) return undefined
    if (path.endsWith(`/assessments/${ASSESSMENT_ID}`)) return detail
    throw new Error(`unexpected API call: ${path}`)
  }) as unknown as PluginHost['api'] & ReturnType<typeof vi.fn>
  renderAt(REVIEW_URL, { host: { api } })
  return api
}

const open = async () => {
  fireEvent.click(await screen.findByRole('button', { name: 'Validar avaliação e plano' }))
  return screen.findByRole('button', { name: 'Sim, validar' })
}

describe('ValidationCard', () => {
  it('counts the characters of the note', async () => {
    review(() => ({}))
    fireEvent.change(await screen.findByLabelText(/Mensagem para o cliente/), { target: { value: 'Olá' } })
    expect(screen.getByText(`3/${NOTE_MAX_LENGTH}`)).toBeInTheDocument()
  })

  it('announces a refused validation as an alert and keeps the dialog open', async () => {
    review(() => { throw new ApiError(409, validatePath(ASSESSMENT_ID)) })
    fireEvent.click(await open())
    expect(await screen.findByRole('alert')).toBeInTheDocument()
    expect(screen.getByRole('button', { name: 'Sim, validar' })).toBeInTheDocument()
  })

  it('after validating it closes the dialog and says so in a toast', async () => {
    review(() => ({ id: ASSESSMENT_ID, status: 'validated' }))
    fireEvent.click(await open())
    expect(await screen.findByText('Avaliação validada. O cliente já vê os resultados e o plano.')).toBeInTheDocument()
    expect(screen.queryByRole('button', { name: 'Sim, validar' })).not.toBeInTheDocument()
  })

  it('says which text applies when there are no actions', async () => {
    review(() => ({}))
    expect(await screen.findByText(/Não há medidas em falta/)).toBeInTheDocument()
  })
})
