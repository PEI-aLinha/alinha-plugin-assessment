import { useEffect, useLayoutEffect, useRef, useState } from 'react'
import { Link, useBlocker, useNavigate, useParams } from 'react-router'
import { ArrowLeft, ArrowRight, Check } from 'lucide-react'
import { ApiError, errorMessage, formatDateTime, LOCALE, TIME_ZONE, useHost, useUserNames, type PluginHost } from '@alinha/plugin-sdk'
import { AIBadge, AnswerSources, AskConsultant, Badge, Button, Card, EmptyState, ErrorState, Eyebrow, LegalAssistant, Markdown, PageHeader, ProgressBar, RadioGroup, SkeletonRows, useToast, type AssistantAnswer } from '@alinha/ui'
import { type AnswerValue, type AssessmentDetail, type AssignedQuestion, type QuestionnaireQuestion, type SavedAnswer } from '../api'
import { answerChangedProblem, isAnswerChanged, useAssessmentDetail, useAssignedQuestion, useSaveAnswer, useSaveAssignedAnswer } from '../assessmentQueries'
import { ANSWER_HINT, ANSWER_LABEL, buildQuestionnaire, type Step } from '../questionnaire'
import { useRefetchOnWindowFocus } from '../refetchOnWindowFocus'
import { DelegationPanel } from './DelegationPanel'
import type { SectionReturn } from './QuestionList'
import { VerificationNote } from './Verification'

/** Paths relative to this page (`…/assessment/:assessmentId/questions/:questionId`). */
const OVERVIEW = '../../..'
/** The organization plugin's task list, where an analyst reaches a delegated question from. */
const TASKS = '../../../../tasks'
/** Said when someone moves on from a question they left unanswered (assessment#29). */
const SKIPPED = 'Pergunta deixada por responder. Pode voltar a ela na Avaliação.'
const sibling = (questionId: string) => `../${encodeURIComponent(questionId)}`

/**
 * One question of the assessment (FR09, US13): the answer options, and beside them what the question means with an
 * example. Choosing an option saves it at once; Anterior / Seguinte move through every question in order.
 * An analyst cannot read the whole assessment: they get only the question delegated to them (assessment#37).
 */
export function QuestionPage() {
  const { can } = useHost()
  return can('assessment', 'read') ? <AssessmentQuestion /> : <AssignedQuestionPage />
}

/** The link at the top of the page; `prefix` is read only by screen readers. */
function BackLink({ to, prefix, label, state }: { to: string; prefix: string; label: string; state?: SectionReturn }) {
  return (
    <Link to={to} relative="path" state={state} className="-mb-4 inline-flex items-center gap-1.5 text-[0.9375rem] font-bold text-brand hover:underline">
      <ArrowLeft className="size-4" aria-hidden /><span className="sr-only">{prefix}</span>{' '}{label}
    </Link>
  )
}

function AssessmentQuestion() {
  const { assessmentId = '', questionId = '' } = useParams()
  const { api, can } = useHost()
  const detail = useAssessmentDetail(assessmentId)
  // Back to this window: show what other tabs or people answered meanwhile (a stale page would keep its own answer).
  useRefetchOnWindowFocus(detail.refetch)
  const back = <BackLink to={OVERVIEW} prefix="Voltar à" label="Avaliação" />

  if (detail.isError) return <>{back}<ErrorState error={detail.error} onRetry={() => void detail.refetch()} /></>
  if (detail.isPending) return <SkeletonRows rows={4} label="A carregar a pergunta…" />

  const questionnaire = buildQuestionnaire(detail.data)
  const index = questionnaire.steps.findIndex((s) => s.question.id === questionId)
  if (index < 0) {
    return (
      <EmptyState headingLevel={1} title="Pergunta não encontrada">
        <Link to={OVERVIEW} relative="path" className="font-bold text-brand hover:underline">Voltar à avaliação</Link>
      </EmptyState>
    )
  }
  const step = questionnaire.steps[index]
  const prev = questionnaire.steps[index - 1]?.question.id
  const next = questionnaire.steps[index + 1]?.question.id
  // Counted within the section (as#34): "Pergunta 3 de 12" reads better than "Pergunta 3 de 207".
  const inSection = questionnaire.steps.filter((s) => s.section.id === step.section.id)
  const position = inSection.findIndex((s) => s.question.id === questionId) + 1

  // FR21: grounded on this control's text, of the catalogue version this assessment was made with, not of a newer one.
  const ask = (question: string) => askAssistant(api, question, {
    framework: detail.data.framework,
    controlId: step.control.id,
    catalogueVersion: detail.data.catalogueVersion,
  })

  return (
    <>
      {/* Back to the section's list, which puts the focus on this question again. */}
      <BackLink to={`../../sections/${encodeURIComponent(step.section.id)}`} prefix="Voltar a" label={step.section.name} state={{ fromQuestion: questionId } satisfies SectionReturn} />
      <PageHeader
        title={`Pergunta ${position} de ${step.section.total}`}
        subtitle={`${step.section.name} · ${detail.data.catalogueTitle}`}
        actions={can('assistant', 'ask') && (
          <LegalAssistant key={step.question.id} onAsk={(typed) => ask(withQuestion(typed, step.question.text))} />
        )}
      />
      <ProgressBar value={questionnaire.answered} max={questionnaire.total} label="Progresso da avaliação" />
      <div className="mt-4 grid gap-6 lg:grid-cols-[minmax(0,1fr)_340px]">
        <div className="flex min-w-0 flex-col gap-4">
          <QuestionCard key={step.question.id} assessment={detail.data} step={step} prev={prev} next={next} />
          {can('assessment', 'delegate') && <DelegationPanel assessment={detail.data} questionId={step.question.id} />}
        </div>
        <Explanation key={`explain-${step.question.id}`} question={step.question} ask={can('assistant', 'ask') ? ask : undefined} />
      </div>
    </>
  )
}

const MAX_ASSISTANT_QUESTION = 1000

/** The backend's message is already in Portuguese. */
async function askAssistant(api: PluginHost['api'], question: string, page: { framework: string; controlId: string; catalogueVersion?: number }) {
  try {
    return await api<AssistantAnswer>('/ai/assistant/ask', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ question, ...page }),
    })
  } catch (error) {
    throw new Error(errorMessage(error), { cause: error })
  }
}

/** Below this room, a cut question says too little to be worth sending. */
const MIN_QUOTED_QUESTION = 40

/** `before` followed by the question in «», cut so that the whole fits the assistant's limit. */
function quoting(before: string, question: string) {
  const room = MAX_ASSISTANT_QUESTION - before.length - '«»'.length
  return `${before}«${question.length > room ? `${question.slice(0, room - 1)}…` : question}»`
}

/**
 * The person's words first (only the start reaches the search), then the question they are looking at, which the
 * assistant does not otherwise get. Left as typed when there is hardly any room for it.
 */
function withQuestion(typed: string, question: string) {
  const before = `${typed}\n\nPergunta do questionário em que estou: `
  return MAX_ASSISTANT_QUESTION - before.length < MIN_QUOTED_QUESTION ? typed : quoting(before, question)
}

/**
 * The question delegated to an analyst (assessment#37), alone: no progress, no other questions. They reach it from
 * their task list and go back there.
 */
function AssignedQuestionPage() {
  const { assessmentId = '', questionId = '' } = useParams()
  const assigned = useAssignedQuestion(assessmentId, questionId)
  useRefetchOnWindowFocus(assigned.refetch)
  const { api, can } = useHost()
  const back = (
    <Link to={TASKS} relative="path" className="-mb-4 inline-flex items-center gap-1.5 text-[0.9375rem] font-bold text-brand hover:underline">
      <ArrowLeft className="size-4" aria-hidden /><span className="sr-only">Voltar a</span>{' '}As minhas tarefas
    </Link>
  )

  if (assigned.isError) {
    // 404: no open task gives them this question (QUESTION_NOT_ASSIGNED), or it is not part of the assessment.
    if (assigned.error instanceof ApiError && assigned.error.status === 404) {
      return <>{back}<EmptyState headingLevel={1} title="Pergunta não encontrada">{errorMessage(assigned.error)}</EmptyState></>
    }
    return <>{back}<ErrorState error={assigned.error} onRetry={() => void assigned.refetch()} /></>
  }
  if (assigned.isPending) return <SkeletonRows rows={4} label="A carregar a pergunta…" />

  return (
    <>
      {back}
      <PageHeader title="Pergunta atribuída" subtitle={`${assigned.data.control.title} · ${assigned.data.catalogueTitle}`} />
      <div className="mt-4 grid gap-6 lg:grid-cols-[minmax(0,1fr)_340px]">
        <AssignedQuestionCard key={assigned.data.question.id} assigned={assigned.data} />
        <Explanation key={`explain-${assigned.data.question.id}`} question={assigned.data.question}
          ask={can('assistant', 'ask')
            // shortcut: no catalogueVersion (AssignedQuestion does not carry it), so the newest catalogue grounds the
            // explanation. Right while each framework has only v1; add the field to the contract before any v2 (RNF18).
            ? (text) => askAssistant(api, text, { framework: assigned.data.framework, controlId: assigned.data.control.id })
            : undefined} />
      </div>
    </>
  )
}

function AssignedQuestionCard({ assigned }: { assigned: AssignedQuestion }) {
  const { can } = useHost()
  const navigate = useNavigate()
  const { question, control } = assigned
  const editable = assigned.status === 'draft' && can('assessment', 'answer-assigned')
  const save = useSaveAssignedAnswer(assigned.assessmentId, question.id)
  const [saveState, setSaveState] = useState<SaveState>('idle')
  const saving = saveState === 'saving'
  useHoldWhileSaving(saveState)
  useAnswerKeys({ enabled: !saving, onEnter: () => void navigate(TASKS, { relative: 'path' }) })

  return (
    <Card className="flex flex-col gap-5 px-7 py-6 max-md:px-5">
      <div className="flex flex-col gap-2.5">
        <p className="flex flex-wrap items-center gap-2">
          {control.technical ? <Badge tone="dark">Pergunta técnica</Badge> : <Badge tone="neutral">Pergunta de gestão</Badge>}
          <span className="text-[0.8125rem] font-semibold text-ink-soft">{control.title}</span>
        </p>
        <h2 className="text-[1.0625rem] font-extrabold leading-snug">{question.text}</h2>
      </div>

      {editable
        ? <AnswerOptions question={question} save={(answer, version) => save.mutateAsync({ answer, version })} saving={saving} onSaveStateChange={setSaveState} />
        : <ReadOnlyAnswer answer={question.answer} answeredAt={question.answeredAt} />}
      {/* The analyst answering the question sees a provider's result too, as the Designated Officer does (as#10). */}
      <VerificationNote verification={question.verification} answer={question.answer} />

      <div className="flex justify-end">
        <Button disabled={saving} onClick={() => void navigate(TASKS, { relative: 'path' })}>Voltar às tarefas</Button>
      </div>
    </Card>
  )
}

function QuestionCard({ assessment, step, prev, next }: { assessment: AssessmentDetail; step: Step; prev?: string; next?: string }) {
  const { can } = useHost()
  const navigate = useNavigate()
  const toast = useToast()
  const { question, control } = step
  const editable = assessment.status === 'draft' && can('assessment', 'answer')
  const save = useSaveAnswer(assessment.id)
  // Leaving the page while a save is on its way would drop a choice still waiting to be sent: wait for it.
  const [saveState, setSaveState] = useState<SaveState>('idle')
  const saving = saveState === 'saving'
  const go = (to: string) => void navigate(to, { relative: 'path' })
  const forward = next ? sibling(next) : OVERVIEW
  // Moving on is never blocked by a missing answer, but it is said, so a skipped question is not forgotten (as#29).
  // The cached assessment already has a saved choice: moving on waits for the save.
  const goForward = () => {
    if (editable && question.answer === null) toast.show(SKIPPED, 'info')
    go(forward)
  }
  // After a failed save the last choice is not stored: say so instead of "Progresso guardado".
  const saveLater = () => {
    if (saveState === 'failed') toast.show('A última resposta não ficou guardada. As outras estão guardadas.', 'error')
    else toast.show('Progresso guardado. Pode continuar quando quiser.', 'success')
    go(OVERVIEW)
  }
  useHoldWhileSaving(saveState)
  // Enter is "Seguinte" (or "Terminar"), except on a focused button or link, while typing or in a dialog.
  useAnswerKeys({ enabled: !saving, onEnter: goForward })

  return (
    <Card className="flex flex-col gap-5 px-7 py-6 max-md:px-5">
      <div className="flex flex-col gap-2.5">
        <p className="flex flex-wrap items-center gap-2">
          {control.technical ? <Badge tone="dark">Pergunta técnica</Badge> : <Badge tone="neutral">Pergunta de gestão</Badge>}
          <span className="text-[0.8125rem] font-semibold text-ink-soft">{control.title}</span>
        </p>
        <h2 className="text-[1.0625rem] font-extrabold leading-snug">{question.text}</h2>
      </div>

      {editable
        ? <AnswerOptions question={question} save={(answer, version) => save.mutateAsync({ questionId: question.id, answer, version })} saving={saving} onSaveStateChange={setSaveState} />
        : <ReadOnlyAnswer answer={question.answer} answeredAt={question.answeredAt} />}
      <AnsweredBy subject={question.answer === null ? null : question.answeredBy} />
      <VerificationNote verification={question.verification} answer={question.answer} />

      <div className="flex flex-wrap items-center justify-between gap-2">
        <Button variant="secondary" disabled={!prev || saving} icon={<ArrowLeft className="size-4" aria-hidden />} onClick={() => prev && go(sibling(prev))}>Anterior</Button>
        <div className="flex flex-wrap justify-end gap-2">
          {editable && <Button variant="secondary" disabled={saving} onClick={saveLater}>Guardar e continuar depois</Button>}
          {/* After the last question, out the same way as the other exits. */}
          <Button disabled={saving} onClick={goForward}>{next ? <>Seguinte<ArrowRight className="size-4" aria-hidden /></> : 'Terminar'}</Button>
        </div>
      </div>
    </Card>
  )
}

/** `failed`: nothing is on its way and the last save failed (the choice went back to the server's answer). */
type SaveState = 'idle' | 'saving' | 'failed'

/**
 * The options, saved as soon as one is chosen. Saves go one at a time and the last choice always wins: a choice
 * made while a save is on its way is sent when that one ends. A failed save shows an error and goes back to the
 * answer the server has. The page keeps the save state so it can hold navigation until the last choice is saved.
 * Each save sends the version of the answer it replaces; when the assessment is reloaded (the tab gets focus again,
 * or a save was refused because the answer changed elsewhere) the options follow the answer the server has (as#38).
 * Every pick is sent, also the one already shown, so a stale tab finds out (409) instead of keeping its own answer.
 * Such a 409 is not a toast: a notice under the options says which answer is saved and who changed it.
 */
function AnswerOptions({ question, save, saving, onSaveStateChange: setSaveState }: {
  question: QuestionnaireQuestion
  save: (answer: AnswerValue, version: number) => Promise<SavedAnswer>
  saving: boolean
  onSaveStateChange: (state: SaveState) => void
}) {
  const toast = useToast()
  const [choice, setChoice] = useState<AnswerValue | null>(question.answer)
  const [savedAt, setSavedAt] = useState<string | null>(null)
  const wanted = useRef<AnswerValue | null>(question.answer)
  const inFlight = useRef(false)
  const serverAnswer = useRef<AnswerValue | null>(question.answer)
  const serverVersion = useRef(question.version)
  // The version a save refused with 409 had sent: the notice waits for a reload newer than it (it brings the author).
  const [conflict, setConflict] = useState<{ sentVersion: number } | null>(null)

  // A reloaded assessment with a newer answer: show it. While a save of this page is on its way it waits, and the
  // check runs again when the save ends (`saving`). Versions only grow, so an older one is a cache still catching up.
  useEffect(() => {
    if (inFlight.current || question.version <= serverVersion.current) return
    serverAnswer.current = question.answer
    serverVersion.current = question.version
    wanted.current = question.answer
    setChoice(question.answer)
  }, [question.answer, question.version, saving])

  const send = (answer: AnswerValue) => {
    inFlight.current = true
    setSaveState('saving')
    let failed = false
    const sentVersion = serverVersion.current
    save(answer, sentVersion)
      .then((saved) => {
        serverAnswer.current = saved.answer
        // Stored. Without its new version the query reloads (assessmentQueries.ts) and the effect above takes it.
        if (saved.version !== undefined) serverVersion.current = saved.version
        setSavedAt(saved.answeredAt)
      })
      .catch((error: unknown) => {
        failed = true
        if (isAnswerChanged(error)) {
          // The body has the saved answer: show it now, without waiting for the reload.
          const current = answerChangedProblem(error)
          if (current) {
            serverAnswer.current = current.answer
            serverVersion.current = current.version
          }
          setConflict({ sentVersion })
        } else {
          toast.show(errorMessage(error), 'error')
        }
        wanted.current = serverAnswer.current
        setChoice(serverAnswer.current)
      })
      .finally(() => {
        inFlight.current = false
        if (wanted.current !== null && wanted.current !== serverAnswer.current) send(wanted.current)
        else setSaveState(failed ? 'failed' : 'idle')
      })
  }

  const choose = (answer: AnswerValue) => {
    setConflict(null)
    setChoice(answer)
    wanted.current = answer
    if (!inFlight.current) send(answer)
  }
  // The digit keys pick the options in the order they are shown, as many as there are (at most 4 today).
  useAnswerKeys({
    enabled: true,
    onDigit: (n) => {
      const option = question.options[n - 1]
      if (!option) return
      choose(option)
      document.querySelector<HTMLInputElement>(`input[name="resposta"][value="${option}"]`)?.focus()
    },
  })

  return (
    <div className="flex flex-col gap-2">
      <RadioGroup name="resposta" legend="A sua resposta" value={choice} onChange={choose} onReselect={choose} columns={2}
        options={question.options.map((o) => ({ value: o, label: ANSWER_LABEL[o], hint: ANSWER_HINT[o] }))} />
      {question.options.length > 1 && (
        <p className="text-[0.75rem] text-muted max-md:hidden">Pelo teclado: 1 a {question.options.length} escolhem a resposta, Enter passa à seguinte.</p>
      )}
      {/* Always rendered, so screen readers announce it when a save fills it in. */}
      <p role="status" className="flex min-h-5 items-center gap-1.5 text-[0.8125rem] font-semibold text-ink-soft">
        {saving ? 'A guardar…' : savedAt && <><Check className="size-4 text-signal" aria-hidden />Resposta guardada às {timeOf(savedAt)}</>}
      </p>
      {conflict && question.answer !== null && question.version > conflict.sentVersion && (
        <AnswerChangedNotice question={question} answer={question.answer} />
      )}
    </div>
  )
}

/**
 * Holds any move away from the question (sidebar, a link, the browser's back button) until the last choice is
 * saved, then lets it through: a choice still on its way is not lost. When that save fails, the move is cancelled
 * so the person stays and sees the error and the answer that is really saved. Closing the tab cannot wait, so the
 * browser asks first.
 */
function useHoldWhileSaving(state: SaveState) {
  const saving = state === 'saving'
  const blocker = useBlocker(saving)
  useEffect(() => {
    if (blocker.state !== 'blocked' || saving) return
    if (state === 'failed') blocker.reset()
    else blocker.proceed()
  }, [blocker, saving, state])
  useEffect(() => {
    if (!saving) return undefined
    const warn = (e: BeforeUnloadEvent) => e.preventDefault()
    window.addEventListener('beforeunload', warn)
    return () => window.removeEventListener('beforeunload', warn)
  }, [saving])
}

/**
 * Keyboard shortcuts of the question page. Ignored with a modifier, when a held key repeats (a held Enter would skip
 * question after question), while typing, and while a dialog is open.
 */
function useAnswerKeys({ enabled, onDigit, onEnter }: { enabled: boolean; onDigit?: (n: number) => void; onEnter?: () => void }) {
  const handlers = useRef({ onDigit, onEnter })
  useLayoutEffect(() => { handlers.current = { onDigit, onEnter } })
  useEffect(() => {
    if (!enabled) return undefined
    const onKey = (e: KeyboardEvent) => {
      if (e.repeat || e.metaKey || e.ctrlKey || e.altKey || e.shiftKey) return
      const target = e.target instanceof HTMLElement ? e.target : null
      if (target?.closest('textarea, input:not([type="radio"]), select, [contenteditable="true"]')) return
      if (dialogOpen()) return
      const { onDigit: digit, onEnter: enter } = handlers.current
      if (e.key === 'Enter' && enter) {
        // A focused button or link keeps its own Enter.
        if (target?.closest('button, a')) return
        e.preventDefault()
        enter()
      } else if (/^[1-9]$/.test(e.key) && digit) {
        e.preventDefault()
        digit(Number(e.key))
      }
    }
    window.addEventListener('keydown', onKey)
    return () => window.removeEventListener('keydown', onKey)
  }, [enabled])
}

/** A dialog someone can see: one kept mounted but hidden (or hidden from assistive tech) does not count. */
const dialogOpen = () =>
  [...document.querySelectorAll<HTMLElement>('[role="dialog"], [role="alertdialog"]')]
    .some((el) => !el.closest('[hidden], [aria-hidden="true"]'))

/**
 * Says whose answer this is when someone else gave it, e.g. the analyst the question was delegated to (assessment#4),
 * so the Designated Officer knows it is not their own. Nothing for their own answers or older ones without an author.
 */
function AnsweredBy({ subject }: { subject: string | null | undefined }) {
  const { user } = useHost()
  const { nameOf } = useUserNames([subject])
  if (!subject || subject === user?.id) return null
  return <p className="-mt-2 text-[0.8125rem] font-semibold text-ink-soft">Resposta dada por {nameOf(subject)}.</p>
}

/**
 * After a save refused because the answer changed elsewhere (409, as#38): which answer is saved and who changed it,
 * the person themselves in another tab, someone else, or nobody known (answers saved before as#4 have no author).
 */
function AnswerChangedNotice({ question, answer }: { question: QuestionnaireQuestion; answer: AnswerValue }) {
  const { user } = useHost()
  const { nameOf } = useUserNames([question.answeredBy])
  const saved = `A resposta guardada é «${ANSWER_LABEL[answer]}».`
  const by = question.answeredBy
  const at = question.answeredAt ? timeOf(question.answeredAt) : null
  const text = !by || !at ? `Esta resposta foi alterada entretanto. ${saved}`
    : by === user?.id ? `Mudou esta resposta noutro separador às ${at}. ${saved}`
      : `${nameOf(by)} alterou esta resposta às ${at}. ${saved}`
  return <p role="alert" className="rounded-[10px] bg-paper-soft px-3 py-2 text-[0.8125rem] font-semibold text-ink">{text}</p>
}

function ReadOnlyAnswer({ answer, answeredAt }: { answer: AnswerValue | null; answeredAt: string | null }) {
  return (
    <div className="rounded-[14px] bg-paper-soft p-4">
      <Eyebrow>Resposta</Eyebrow>
      <p className="mt-1 text-[1rem] font-bold">{answer ? ANSWER_LABEL[answer] : 'Sem resposta'}</p>
      {answeredAt && <p className="mt-1 text-[0.8125rem] text-muted">Respondida a {formatDateTime(answeredAt)}</p>}
    </div>
  )
}

/**
 * US33: what the question means, with an example, written by the team in the catalogue. Below it, on request, the AI's
 * explanation, labelled. It only explains: the answer is the person's (AI drafts, humans decide).
 */
function Explanation({ question, ask }: { question: QuestionnaireQuestion; ask?: (text: string) => Promise<AssistantAnswer> }) {
  return (
    <section aria-labelledby="explicacao" className="flex flex-col gap-3.5 self-start rounded-[18px] bg-brand-deep p-[26px] max-md:p-5">
      <h2 id="explicacao" className="text-[1.1875rem] font-extrabold leading-snug text-white">O que significa esta pergunta?</h2>
      <p className="text-[0.9375rem] leading-relaxed text-brand-soft">{question.explanation}</p>
      <div className="rounded-[12px] bg-brand px-4 py-3.5">
        <h3 className="text-[0.8125rem] font-bold text-white">Exemplo</h3>
        <p className="text-[0.8125rem] leading-relaxed text-brand-soft">{question.example}</p>
      </div>
      {ask && <AiExplanation question={question.text} ask={ask} />}
    </section>
  )
}

function AiExplanation({ question, ask }: { question: string; ask: (text: string) => Promise<AssistantAnswer> }) {
  const [answer, setAnswer] = useState<AssistantAnswer | null>(null)
  const [error, setError] = useState<string | null>(null)
  const [asking, setAsking] = useState(false)
  const explain = async () => {
    setAsking(true)
    setError(null)
    try {
      setAnswer(await ask(quoting('Explica em linguagem simples o que quer saber esta pergunta do questionário e o que devo confirmar para responder: ', question)))
    } catch (failure) {
      setError(failure instanceof Error ? failure.message : 'Não foi possível obter uma explicação agora.')
    } finally {
      setAsking(false)
    }
  }

  return (
    <>
      {!answer && <Button variant="secondary" loading={asking} onClick={() => void explain()}>Explicar com IA</Button>}
      {error && <p role="alert" className="text-[0.8125rem] font-semibold text-white">{error}</p>}
      {/* Mounted empty from the start: a live region that appears with its content is often not announced. */}
      <div aria-live="polite" className={answer ? 'flex flex-col gap-3 rounded-[12px] bg-paper p-4 text-[0.875rem] leading-relaxed text-ink' : undefined}>
        {answer && (
          <>
            <AIBadge kind="info" />
            <Markdown text={answer.text} />
            <AnswerSources sources={answer.sources} />
            {/* FR21: the consultant one click away, with the question on screen rather than the prompt around it. */}
            <AskConsultant email={answer.consultantEmail} question={question} />
          </>
        )}
      </div>
    </>
  )
}

const timeOf = (iso: string) =>
  new Intl.DateTimeFormat(LOCALE, { hour: '2-digit', minute: '2-digit', timeZone: TIME_ZONE }).format(new Date(iso))
