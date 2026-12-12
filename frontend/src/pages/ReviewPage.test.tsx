import { screen } from '@testing-library/react'
import { describe, expect, it, vi } from 'vitest'
import { ApiError, type PluginHost } from '@alinha/plugin-sdk'
import { ASSESSMENTS_PATH, type AssessmentStatus } from '../api'
import { aiSuggestionsPath } from '../aiSuggestions'
import { ASSESSMENT_ID, aiSuggestionsReady, assessmentDetail, assessmentPage, assessmentResults } from '../test/fixtures'
import { ROADMAP_PATH, validatePath } from '../roadmap'
import { REVIEW_URL, renderAt } from '../test/renderWithHost'

const OLDER_ID = '9e9e9e9e-0000-4000-8000-000000000009'

const action = { id: 'a-1', controlId: 'CTRL-A', title: 'Fazer cópias de segurança', priority: 'high', owner: 'responsible', dueOn: null, baseRank: 1, rank: 1, proposed: false, legalReferences: [], evidence: [], linkedRisks: [] }

function fakeApi(statuses: AssessmentStatus[], actions: unknown[] = [action]) {
  // The list is newest first; the first one has ASSESSMENT_ID, the others get other ids.
  const items = statuses.map((status, i) => assessmentDetail({ status, id: i === 0 ? ASSESSMENT_ID : `${OLDER_ID.slice(0, -1)}${i}` }))
  return vi.fn(async (path: string) => {
    if (path === ASSESSMENTS_PATH) return assessmentPage(items)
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

describe('ReviewPage', () => {
  it('shows the AI suggestions of the latest evaluated assessment, skipping a newer draft', async () => {
    const api = fakeApi(['draft', 'evaluated', 'validated'])
    renderAt(REVIEW_URL, { host: { api } })

    expect(await screen.findByRole('heading', { name: 'Sugestões da IA' })).toBeInTheDocument()
    expect(await screen.findByText('Ativar autenticação multifator')).toBeInTheDocument()
    expect(screen.getAllByRole('button', { name: 'Aceitar' })).toHaveLength(3)
    expect(asked(api, aiSuggestionsPath(`${OLDER_ID.slice(0, -1)}1`))).toBe(true)
  })

  it('with every control met it offers validation and no AI panel', async () => {
    const api = fakeApi(['evaluated'], [])
    renderAt(REVIEW_URL, { host: { api } })

    const button = await screen.findByRole('button', { name: 'Validar avaliação e plano' })
    expect(screen.queryByRole('heading', { name: 'Sugestões da IA' })).not.toBeInTheDocument()
    expect(screen.getByRole('heading', { name: 'Respostas do cliente' })).toBeInTheDocument()
    button.click()

    await vi.waitFor(() => expect(asked(api, validatePath(ASSESSMENT_ID))).toBe(true))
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
})
