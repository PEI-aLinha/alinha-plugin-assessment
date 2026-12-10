import { screen, within } from '@testing-library/react'
import { describe, expect, it, vi } from 'vitest'
import { ApiError, type PluginHost } from '@alinha/plugin-sdk'
import { ROADMAP_PATH, validatePath, type Roadmap, type RoadmapAction } from '../roadmap'
import { ROADMAP_URL, renderAt } from '../test/renderWithHost'

const ASSESSMENT = 'as-1'

function action(id: string, title: string, rank: number): RoadmapAction {
  return { id, controlId: id, title, priority: 'high', owner: 'responsible', dueOn: '2027-01-06', baseRank: rank, rank, proposed: false }
}

function roadmap(overrides: Partial<Roadmap> = {}): Roadmap {
  return {
    id: 'rm-1', assessmentId: ASSESSMENT, framework: 'nis2-qnrcs', generatedAt: '2026-12-07T10:00:00Z', validated: false,
    actions: [action('CTRL-A', 'Inventariar os sistemas', 2), action('CTRL-B', 'Fazer cópias de segurança', 1)],
    ...overrides,
  }
}

function fakeApi(answer: () => unknown) {
  return vi.fn(async (path: string) => {
    if (path === ROADMAP_PATH) return answer()
    if (path === validatePath(ASSESSMENT)) return { id: ASSESSMENT, status: 'validated' }
    throw new Error(`unexpected API call: ${path}`)
  }) as unknown as PluginHost['api'] & ReturnType<typeof vi.fn>
}

const titles = () => within(screen.getByRole('list', { name: 'Ações do roadmap' })).getAllByRole('listitem').map((li) => li.textContent)

describe('RoadmapPage', () => {
  it("shows the actions in the server's order, with no AI order or label (RF22 is the consultant's AI suggestions)", async () => {
    renderAt(ROADMAP_URL, { host: { api: fakeApi(() => roadmap()) } })

    expect(await screen.findByRole('list', { name: 'Ações do roadmap' })).toBeInTheDocument()
    const items = titles()
    expect(items[0]).toContain('Fazer cópias de segurança')
    expect(items[1]).toContain('Inventariar os sistemas')
    expect(screen.queryByText(/Ordem proposta pela IA|segundo a IA|Gerado por IA|Proposta pela IA/)).toBeNull()
  })

  it('the consultant is pointed to the AI suggestions on «Revisão» and validates the roadmap', async () => {
    const api = fakeApi(() => roadmap())
    renderAt(ROADMAP_URL, { host: { api } })

    expect(await screen.findByText(/Reveja a avaliação e as sugestões da IA/)).toBeInTheDocument()
    const button = screen.getByRole('button', { name: 'Validar avaliação e plano' })
    button.click()

    await vi.waitFor(() => expect(api.mock.calls.some(([path]) => path === validatePath(ASSESSMENT))).toBe(true))
  })

  it('with no actions (every control met) the consultant can still validate', async () => {
    const api = fakeApi(() => roadmap({ actions: [] }))
    renderAt(ROADMAP_URL, { host: { api } })

    expect(await screen.findByText(/Não há ações/)).toBeInTheDocument()
    screen.getByRole('button', { name: 'Validar avaliação e plano' }).click()

    await vi.waitFor(() => expect(api.mock.calls.some(([path]) => path === validatePath(ASSESSMENT))).toBe(true))
  })

  it('without the review permission there is no validate button', async () => {
    renderAt(ROADMAP_URL, { host: { api: fakeApi(() => roadmap()), can: (resource) => resource !== 'assessment' } })

    expect(await screen.findByRole('list', { name: 'Ações do roadmap' })).toBeInTheDocument()
    expect(screen.queryByRole('button', { name: 'Validar avaliação e plano' })).not.toBeInTheDocument()
  })

  it('after validation the client sees the validated roadmap, without the validate button', async () => {
    renderAt(ROADMAP_URL, { host: { api: fakeApi(() => roadmap({ validated: true })), can: () => false } })

    expect(await screen.findByText('Roadmap validado pela equipa de consultoria.')).toBeInTheDocument()
    expect(titles()[0]).toContain('Fazer cópias de segurança')
    expect(screen.queryByRole('button', { name: 'Validar avaliação e plano' })).not.toBeInTheDocument()
  })

  it('before validation the client is told it is under review, with no actions', async () => {
    const underReview = () => {
      throw new ApiError(409, ROADMAP_PATH, undefined, { code: 'ROADMAP_UNDER_REVIEW', title: 'Em revisão' })
    }
    renderAt(ROADMAP_URL, { host: { api: fakeApi(underReview), can: () => false } })

    expect(await screen.findByRole('heading', { name: 'Em revisão' })).toBeInTheDocument()
    expect(screen.queryByRole('list', { name: 'Ações do roadmap' })).not.toBeInTheDocument()
  })
})
