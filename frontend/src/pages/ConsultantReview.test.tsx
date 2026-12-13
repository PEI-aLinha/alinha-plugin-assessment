import { fireEvent, screen, waitFor, within } from '@testing-library/react'
import { describe, expect, it, vi } from 'vitest'
import { ApiError, type PluginHost } from '@alinha/plugin-sdk'
import { ASSESSMENTS_PATH, assessmentPath, type AssessmentStatus } from '../api'
import { ASSESSMENT_ID, assessmentDetail, assessmentPage, assessmentResults, aiSuggestionsReady } from '../test/fixtures'
import { ASSIGNEES_PATH, assignmentPath, commentsPath, remindPath, returnPath, type ReviewComment } from '../review'
import { ROADMAP_PATH } from '../roadmap'
import { BASE, REVIEW_URL, renderAt } from '../test/renderWithHost'

const ANALYST = 'sub-analyst'
const action = { id: 'a-1', controlId: 'PR.GA-3-B', title: 'Ativar autenticação multifator', priority: 'high', owner: 'technical', dueOn: null, baseRank: 1, rank: 1, proposed: false, legalReferences: [], evidence: [], linkedRisks: [] }

const returned: ReviewComment = {
  id: 'c-1', kind: 'returned', side: 'consultant', authorId: 'sub-consultant', controlId: null, questionId: null,
  body: 'Reveja as cópias de segurança.', createdAt: '2026-12-11T10:00:00Z',
}

interface Call { path: string; method: string; body?: Record<string, unknown> }

function fakeApi(status: AssessmentStatus, { thread = [] as ReviewComment[], validated = false, assigned = null as string | null, failRemind = false } = {}) {
  const calls: Call[] = []
  const api = vi.fn(async (path: string, init?: RequestInit) => {
    const method = init?.method ?? 'GET'
    const body = init?.body ? JSON.parse(init.body as string) as Record<string, unknown> : undefined
    if (path !== '/users/names' && method !== 'GET') calls.push({ path, method, body })
    if (path === '/users/names') {
      const subjects = (body?.subjects ?? []) as string[]
      return { names: Object.fromEntries(subjects.map((s) => [s, { name: s === ANALYST ? 'Ana Analista' : 'Marta Consultora', kind: 'user' }])) }
    }
    if (path === ASSESSMENTS_PATH) return assessmentPage([assessmentDetail({ status })])
    if (path === assessmentPath(ASSESSMENT_ID)) return assessmentDetail({ status })
    if (path.endsWith('/results')) return assessmentResults()
    if (path.endsWith('/ai-suggestions')) return aiSuggestionsReady
    if (path === commentsPath(ASSESSMENT_ID) && method === 'GET') return thread
    if (path === commentsPath(ASSESSMENT_ID)) return { ...returned, id: 'c-2', kind: 'comment', body: String(body?.body) }
    if (path === ROADMAP_PATH) {
      return { id: 'rm-1', assessmentId: ASSESSMENT_ID, framework: 'nis2-qnrcs', generatedAt: '2026-12-07T10:00:00Z', validated, actions: [{ ...action, assigneeId: assigned }] }
    }
    if (path === ASSIGNEES_PATH) return [{ id: ANALYST, role: 'analyst' }]
    if (path === returnPath(ASSESSMENT_ID)) return { id: ASSESSMENT_ID, status: 'draft' }
    if (path === assignmentPath('a-1')) return { ...action, assigneeId: body?.assigneeId }
    if (path === remindPath('a-1')) {
      if (failRemind) throw new ApiError(409, path, undefined, { code: 'REMINDER_TOO_SOON', title: 'Já lembrado' })
      return { result: 'sent' }
    }
    throw new Error(`unexpected API call: ${path}`)
  }) as unknown as PluginHost['api'] & ReturnType<typeof vi.fn>
  return { api, calls }
}

describe('the consultant returns an assessment to the client', () => {
  it('asks for a comment, confirms, and posts it to the return endpoint', async () => {
    const { api, calls } = fakeApi('evaluated')
    renderAt(REVIEW_URL, { host: { api } })

    fireEvent.click(await screen.findByRole('button', { name: 'Devolver ao cliente' }))
    const dialog = await screen.findByRole('dialog')
    const confirm = within(dialog).getByRole('button', { name: 'Devolver' })
    expect(confirm).toBeDisabled()
    fireEvent.change(within(dialog).getByLabelText(/O que o cliente deve rever/), { target: { value: '  Reveja as cópias de segurança.  ' } })
    fireEvent.click(confirm)

    await waitFor(() => expect(calls).toContainEqual({ path: returnPath(ASSESSMENT_ID), method: 'POST', body: { comment: 'Reveja as cópias de segurança.' } }))
  })

  it('does not offer to return a validated assessment', async () => {
    const { api } = fakeApi('validated', { validated: true })
    renderAt(REVIEW_URL, { host: { api } })

    expect(await screen.findByText('Avaliação validada. O cliente já vê os resultados e o plano.')).toBeInTheDocument()
    expect(screen.queryByRole('button', { name: 'Devolver ao cliente' })).not.toBeInTheDocument()
  })
})

describe('the review thread', () => {
  it('shows the messages with their side, and sends a comment about a control', async () => {
    const { api, calls } = fakeApi('evaluated', { thread: [returned] })
    renderAt(REVIEW_URL, { host: { api } })

    const list = await screen.findByRole('list', { name: 'Comentários' })
    expect(within(list).getByText('Reveja as cópias de segurança.')).toBeInTheDocument()
    expect(within(list).getByText('Equipa de consultoria')).toBeInTheDocument()
    expect(within(list).getByText('Avaliação devolvida')).toBeInTheDocument()

    const send = screen.getByRole('button', { name: 'Enviar comentário' })
    expect(send).toBeDisabled()
    fireEvent.change(screen.getByLabelText(/^Comentário/, { selector: 'textarea' }), { target: { value: 'Falta o inventário.' } })
    fireEvent.click(send)

    await waitFor(() => expect(calls).toContainEqual({
      path: commentsPath(ASSESSMENT_ID), method: 'POST', body: { body: 'Falta o inventário.', controlId: null },
    }))
  })

  it('tells the client why the assessment came back, while its answers are open', async () => {
    const { api } = fakeApi('draft', { thread: [returned] })
    renderAt(BASE, { host: { api } })

    expect(await screen.findByText('A equipa de consultoria devolveu a avaliação.')).toBeInTheDocument()
    expect(screen.getAllByText(/Reveja as cópias de segurança\./).length).toBeGreaterThan(0)
  })

  it('does not call a submitted assessment returned', async () => {
    const { api } = fakeApi('evaluated', { thread: [returned] })
    renderAt(BASE, { host: { api } })

    await screen.findByRole('heading', { name: 'Conversa com a equipa de consultoria' })
    expect(screen.queryByText('A equipa de consultoria devolveu a avaliação.')).not.toBeInTheDocument()
  })
})

describe('assigning and reminding from the consultant view', () => {
  it('gives a validated action to a person of the client', async () => {
    const { api, calls } = fakeApi('validated', { validated: true })
    renderAt(REVIEW_URL, { host: { api } })

    const row = await screen.findByRole('list', { name: 'Atribuição das ações' })
    expect(within(row).queryByRole('button', { name: /Lembrar/ })).not.toBeInTheDocument()
    fireEvent.click(within(row).getByRole('combobox', { name: /Pessoa responsável/ }))
    fireEvent.click(await screen.findByRole('option', { name: 'Ana Analista' }))
    fireEvent.click(within(row).getByRole('button', { name: /Atribuir/ }))

    await waitFor(() => expect(calls).toContainEqual({ path: assignmentPath('a-1'), method: 'PUT', body: { assigneeId: ANALYST, dueDate: null } }))
  })

  it('reminds the person who has the action, and says so when they were already reminded today', async () => {
    const { api, calls } = fakeApi('validated', { validated: true, assigned: ANALYST, failRemind: true })
    renderAt(REVIEW_URL, { host: { api } })

    fireEvent.click(await screen.findByRole('button', { name: /Lembrar/ }))

    await waitFor(() => expect(calls).toContainEqual({ path: remindPath('a-1'), method: 'POST', body: undefined }))
    expect(await screen.findByText('Esta pessoa já foi lembrada hoje.')).toBeInTheDocument()
  })
})
