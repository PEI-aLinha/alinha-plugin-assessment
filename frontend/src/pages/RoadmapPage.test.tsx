import { screen, within } from '@testing-library/react'
import { describe, expect, it, vi } from 'vitest'
import { ApiError, type PluginHost } from '@alinha/plugin-sdk'
import { ROADMAP_PATH, validatePath, type Roadmap, type RoadmapAction } from '../roadmap'
import { ROADMAP_URL, renderAt } from '../test/renderWithHost'

const ASSESSMENT = 'as-1'

function action(id: string, title: string, rank: number, extra: Partial<RoadmapAction> = {}): RoadmapAction {
  return { id, controlId: id, title, priority: 'high', owner: 'responsible', dueOn: '2027-01-06', baseRank: rank, rank, proposed: false, ...extra }
}

function roadmap(overrides: Partial<Roadmap> = {}): Roadmap {
  return {
    id: 'rm-1', assessmentId: ASSESSMENT, framework: 'nis2-qnrcs', generatedAt: '2026-12-07T10:00:00Z', validated: false,
    aiOrder: { status: 'ready', aiGenerated: true, model: 'm', promptVersion: 'roadmap.v3', generatedAt: '2026-12-07T10:01:00Z' },
    actions: [
      action('CTRL-A', 'Inventariar os sistemas', 2, { aiRank: 2, aiRationale: 'Depende da cópia de segurança.' }),
      action('CTRL-B', 'Fazer cópias de segurança', 1, { aiRank: 1, aiRationale: 'Fecha a entrada mais provável.' }),
    ],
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
  it("shows the AI's order with its label and each action's rationale", async () => {
    renderAt(ROADMAP_URL, { host: { api: fakeApi(() => roadmap()) } })

    expect(await screen.findByText('Ordem proposta pela IA')).toBeInTheDocument()
    expect(screen.getByText('Proposta pela IA · por validar')).toBeInTheDocument()
    const items = titles()
    expect(items[0]).toContain('Fazer cópias de segurança')
    expect(items[0]).toContain('Fecha a entrada mais provável.')
    expect(items[1]).toContain('Inventariar os sistemas')
    expect(screen.queryByText(/Sugestões de IA/)).not.toBeInTheDocument()
  })

  it('while the AI order is pending, says so and keeps the catalogue order', async () => {
    const pending = roadmap({
      aiOrder: { status: 'pending', aiGenerated: true },
      actions: [action('CTRL-A', 'Inventariar os sistemas', 1), action('CTRL-B', 'Fazer cópias de segurança', 2)],
    })
    renderAt(ROADMAP_URL, { host: { api: fakeApi(() => pending) } })

    expect(await screen.findByText('Sugestões de IA em preparação')).toBeInTheDocument()
    expect(screen.getByText('Por agora, as ações seguem a ordem do catálogo.')).toBeInTheDocument()
    expect(screen.queryByText('Ordem proposta pela IA')).not.toBeInTheDocument()
    expect(titles()[0]).toContain('Inventariar os sistemas')
  })

  it('when the AI failed, shows the unavailable notice with the catalogue order', async () => {
    const failed = roadmap({ aiOrder: { status: 'failed', aiGenerated: true }, actions: [action('CTRL-A', 'Inventariar os sistemas', 1)] })
    renderAt(ROADMAP_URL, { host: { api: fakeApi(() => failed) } })

    expect(await screen.findByText('Sugestões de IA indisponíveis')).toBeInTheDocument()
    expect(screen.queryByText(/segundo a IA/)).not.toBeInTheDocument()
  })

  it('the consultant validates the roadmap', async () => {
    const api = fakeApi(() => roadmap())
    renderAt(ROADMAP_URL, { host: { api } })

    const button = await screen.findByRole('button', { name: 'Validar roadmap' })
    button.click()

    await vi.waitFor(() => expect(api.mock.calls.some(([path]) => path === validatePath(ASSESSMENT))).toBe(true))
  })

  it('without the review permission there is no validate button', async () => {
    renderAt(ROADMAP_URL, { host: { api: fakeApi(() => roadmap()), can: (resource) => resource !== 'assessment' } })

    expect(await screen.findByText('Ordem proposta pela IA')).toBeInTheDocument()
    expect(screen.queryByRole('button', { name: 'Validar roadmap' })).not.toBeInTheDocument()
  })

  it('after validation the client sees the validated order, labelled as the AI proposal validated by the consultant', async () => {
    renderAt(ROADMAP_URL, { host: { api: fakeApi(() => roadmap({ validated: true })), can: () => false } })

    expect(await screen.findByText('Proposta da IA, validada pela consultora')).toBeInTheDocument()
    expect(screen.getByText('Gerado por IA')).toBeInTheDocument()
    expect(titles()[0]).toContain('Fecha a entrada mais provável.')
    expect(screen.queryByRole('button', { name: 'Validar roadmap' })).not.toBeInTheDocument()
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
