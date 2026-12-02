import { screen, within } from '@testing-library/react'
import { describe, expect, it, vi } from 'vitest'
import { ApiError, type PluginHost } from '@alinha/plugin-sdk'
import { ASSESSMENTS_PATH, assessmentPath, type AssessmentStatus } from '../api'
import { resultsPath } from '../results'
import { ASSESSMENT_ID, assessmentDetail, assessmentPage, assessmentResults } from '../test/fixtures'
import { BASE, RESULTS_URL, renderAt } from '../test/renderWithHost'

/** A fake `api` that answers by path, like the backend; [results] answers the results endpoint. */
function fakeApi(status: AssessmentStatus, results: () => unknown = () => assessmentResults()) {
  const detail = assessmentDetail({ status })
  return vi.fn(async (path: string) => {
    if (path === ASSESSMENTS_PATH) return assessmentPage([detail])
    if (path === assessmentPath(ASSESSMENT_ID)) return detail
    if (path === resultsPath(ASSESSMENT_ID)) return results()
    throw new Error(`unexpected API call: ${path}`)
  }) as unknown as PluginHost['api'] & ReturnType<typeof vi.fn>
}

const askedForResults = (api: ReturnType<typeof vi.fn>) => api.mock.calls.some(([path]) => path === resultsPath(ASSESSMENT_ID))

describe('ResultsPage', () => {
  it('before submitting there are no results, and a link back to the assessment', async () => {
    const api = fakeApi('draft')
    const { router } = renderAt(RESULTS_URL, { host: { api } })

    expect(await screen.findByRole('heading', { name: 'Ainda não há resultados' })).toBeInTheDocument()
    screen.getByRole('link', { name: 'Ir para a avaliação' }).click()
    await vi.waitFor(() => expect(router.state.location.pathname).toBe(BASE))
    expect(askedForResults(api)).toBe(false)
  })

  it.each<AssessmentStatus>(['submitted', 'evaluated'])(
    'while %s and not yet validated it says the consultant is reviewing, with no numbers',
    async (status) => {
      const api = fakeApi(status)
      renderAt(RESULTS_URL, { host: { api } })

      expect(await screen.findByRole('heading', { name: 'Em revisão pelo seu consultor' })).toBeInTheDocument()
      expect(screen.queryByText(/%/)).not.toBeInTheDocument()
      expect(screen.queryByText('Nível atual')).not.toBeInTheDocument()
      expect(askedForResults(api)).toBe(false)
    },
  )

  it('after validation it shows current against target level, per area, and what is missing', async () => {
    renderAt(RESULTS_URL, { host: { api: fakeApi('validated') } })

    expect(await screen.findByText('Nenhum nível atingido')).toBeInTheDocument()
    expect(screen.getByText('Ainda abaixo do nível pedido.')).toBeInTheDocument()
    expect(screen.getByText('50%')).toBeInTheDocument()

    const table = screen.getByRole('table', { name: 'Nível atual e medidas cumpridas em cada área' })
    const rows = within(table).getAllByRole('row').slice(1)
    expect(rows.map((r) => within(r).getAllByRole('cell').map((c) => c.textContent?.trim()))).toEqual([
      ['Substancial', 'Substancial', '2 de 2'],
      ['Nenhum Abaixo', 'Substancial', '0 de 1'],
      ['Nenhum Abaixo', 'Substancial', '0 de 1'],
    ])
    expect(rows.map((r) => within(r).getByRole('rowheader').textContent)).toEqual(['Governação', 'Identificar', 'Proteger'])

    const missing = within(screen.getByRole('list', { name: 'Medidas por cumprir' })).getAllByRole('listitem')
    expect(missing.map((m) => m.textContent)).toEqual([
      'Proteger · nível básicoAutenticação multifatorEm falta',
      'Identificar · nível básicoInventário de equipamentosEm parte',
    ])
  })

  it('when every control is compliant there is nothing missing', async () => {
    const all = assessmentResults()
    const compliant = assessmentResults({
      currentLevel: 'substantial',
      coverage: 1,
      controls: all.controls.map((c) => ({ ...c, status: 'compliant' as const })),
    })
    renderAt(RESULTS_URL, { host: { api: fakeApi('validated', () => compliant) } })

    expect(await screen.findByText('Atinge o nível pedido.')).toBeInTheDocument()
    expect(screen.getByText('Todas as medidas avaliadas estão cumpridas.')).toBeInTheDocument()
  })

  // A 5xx: since alinha#260 a 403 is a permission refusal, with its own title and no retry.
  it('an area with every control done is not "below", even when it has no control at the target level', async () => {
    // Governação has only a basic control, done; the target is substantial (alinha#267: the area stops at basic).
    const results = assessmentResults({
      controls: [
        { controlId: 'GR.CO-3-B', title: 'Requisitos legais conhecidos', level: 'basic', status: 'compliant' },
        { controlId: 'PR.GA-3-B', title: 'Autenticação multifator', level: 'basic', status: 'gap' },
      ],
    })
    renderAt(RESULTS_URL, { host: { api: fakeApi('validated', () => results) } })

    const table = await screen.findByRole('table', { name: 'Nível atual e medidas cumpridas em cada área' })
    const governance = within(table).getByRole('rowheader', { name: 'Governação' }).closest('tr')!
    expect(within(governance).getAllByRole('cell')[0].textContent?.trim()).toBe('Básico')
    expect(within(governance).queryByText('Abaixo')).not.toBeInTheDocument()
  })

  it('a failure to load the results offers to try again', async () => {
    const api = fakeApi('validated', () => { throw new ApiError(500, resultsPath(ASSESSMENT_ID)) })
    renderAt(RESULTS_URL, { host: { api } })

    expect(await screen.findByRole('heading', { name: 'Não conseguimos carregar estes dados' })).toBeInTheDocument()
    expect(screen.getByRole('button', { name: 'Tentar de novo' })).toBeInTheDocument()
  })
})
