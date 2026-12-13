import { useState, type ReactNode } from 'react'
import { Link, useSearchParams } from 'react-router'
import { ArrowRight, CheckCircle2, ChevronDown, Clock } from 'lucide-react'
import { errorMessage, useHost } from '@alinha/plugin-sdk'
import { Badge, Button, Card, cn, ErrorState, Eyebrow, Modal, NextSteps, Note, PageHeader, ProgressBar, SkeletonRows, useToast, usePaneMode } from '@alinha/ui'
import { ESSENTIAL_FRAMEWORK, FRAMEWORK, type AssessmentDetail, type AssessmentStatus } from '../api'
import { useAssessmentDetail, useAssessmentList, useDelegations, useSubmitAssessment } from '../assessmentQueries'
import { PageAi, type AiQuestion } from '../components/PageAi'
import { ReviewThread } from '../components/ReviewThread'
import { useReviewThread } from '../reviewQueries'
import { latestReturn } from '../review'
import { buildQuestionnaire, CLASSIFICATION_LABEL, openDelegations, resumeStep, type Questionnaire } from '../questionnaire'
import { StartAssessment } from './StartAssessment'

const TITLE = 'Avaliação'

const AI_QUESTIONS: readonly [AiQuestion, ...AiQuestion[]] = [
  { label: 'Como funciona a avaliação?', question: 'Explica-me, em poucas frases e em linguagem simples, como funciona a avaliação de cibersegurança e como devo responder às perguntas.' },
  { label: 'Por onde começar?', question: 'Com base no andamento da minha avaliação, por que parte devo continuar e porquê?' },
]

// `submitted` and `evaluated` share this label on purpose: `evaluated` only means the Compliance Engine has run,
// which is internal. For the client both are the same thing, the consulting team still reviewing it (as#36).
const IN_REVIEW = 'Submetida · em revisão pela equipa de consultoria'

export const STATUS_LABEL: Record<AssessmentStatus, string> = {
  draft: 'Em curso',
  submitted: IN_REVIEW,
  evaluated: IN_REVIEW,
  validated: 'Aprovada pela equipa de consultoria',
}

/** The NIS2 assessment: start it, or see the progress per section and continue where the user stopped. */
export function AssessmentPage() {
  const list = useAssessmentList()
  // Newest first (the API sorts by updatedAt): the one the user worked on last.
  // NIS2 first; an organization outside it works on the essential practices instead (item 19).
  const current = list.data?.items.find((a) => a.framework === FRAMEWORK)
    ?? list.data?.items.find((a) => a.framework === ESSENTIAL_FRAMEWORK)
  const detail = useAssessmentDetail(current?.id)

  const header = <PageHeader title={TITLE} subtitle={current?.framework === ESSENTIAL_FRAMEWORK
    ? 'Questionário com as boas práticas essenciais de cibersegurança para a sua organização.'
    : 'Questionário sobre as práticas de cibersegurança da organização, alinhado com o regime NIS2.'} />
  if (list.isError) return <>{header}<ErrorState error={list.error} onRetry={() => void list.refetch()} /></>
  if (list.isPending) return <>{header}<SkeletonRows rows={6} label="A carregar a avaliação…" /></>

  if (!current) return <>{header}<StartAssessment /></>

  if (detail.isError) return <>{header}<ErrorState error={detail.error} onRetry={() => void detail.refetch()} /></>
  if (detail.isPending) return <>{header}<SkeletonRows rows={6} label="A carregar a avaliação…" /></>
  return <>{header}<PageAi questions={AI_QUESTIONS} /><Overview assessment={detail.data} /></>
}

function Overview({ assessment }: { assessment: AssessmentDetail }) {
  const { can } = useHost()
  const inPane = usePaneMode()
  // While they load (or if they fail) the overview counts as if nothing were delegated: a count, not a decision.
  const delegations = useDelegations(assessment.id, can('assessment', 'delegate'))
  const questionnaire = buildQuestionnaire(assessment, openDelegations(delegations.data))
  const { answered, total } = questionnaire
  const waiting = questionnaire.sections.reduce((n, s) => n + s.waiting, 0)
  const resume = resumeStep(questionnaire)
  const draft = assessment.status === 'draft'
  const validated = assessment.status === 'validated'
  // From the team page's "Atribuir perguntas" (`?delegate=1`): questions are picked inside each section.
  const [params] = useSearchParams()
  const delegating = params.has('delegate') && draft && can('assessment', 'delegate')
  const cta = !draft ? 'ver respostas' : answered < total ? 'responder à próxima pergunta' : 'rever respostas'
  const questionLink = (questionId: string) => `${assessment.id}/questions/${encodeURIComponent(questionId)}`
  const thread = useReviewThread(assessment.id)
  // Only while the answers are open again: after the next submission the reason is history, read in the thread.
  const returned = draft ? latestReturn(thread.data ?? []) : undefined

  return (
    <div className={cn('grid', inPane ? 'gap-3' : 'gap-6 lg:grid-cols-[minmax(0,1fr)_320px]')}>
      <div className={cn('flex min-w-0 flex-col', inPane ? 'gap-2.5' : 'gap-4')}>
        <ProgressCard to={resume && questionLink(resume.question.id)} label={cta}>
          <div className="flex flex-wrap items-center justify-between gap-2">
            <Eyebrow>{assessment.catalogueTitle}</Eyebrow>
            <Badge tone={draft ? 'signal' : 'neutral'}>{STATUS_LABEL[assessment.status]}</Badge>
          </div>
          <p className={cn('font-extrabold', inPane ? 'text-xl' : 'text-3xl')}>
            {answered} <span className="text-base font-semibold text-ink-soft">de {total} perguntas respondidas</span>
          </p>
          <ProgressBar value={answered} max={total} label="Progresso da avaliação" />
          {inPane ? null : assessment.framework === ESSENTIAL_FRAMEWORK ? (
            <p className="text-sm text-ink-soft">
              A organização não está obrigada ao regime NIS2. Estas boas práticas não são uma obrigação, mas protegem
              qualquer empresa. Têm um nível base e um nível recomendado, e dão-lhe um plano de ação como o de qualquer avaliação.
            </p>
          ) : (
            <p className="text-sm text-ink-soft">
              {assessment.nis2ClassificationOfficial ? 'Classificação NIS2 oficial (CNCS)' : 'Classificação NIS2 indicativa'}:{' '}
              <strong>{CLASSIFICATION_LABEL[assessment.nis2Classification]}</strong>. Por isso, as perguntas vão até ao
              nível {assessment.maxScaleLevel.label.toLocaleLowerCase('pt-PT')}.
              {!assessment.nis2ClassificationOfficial && ' A classificação oficial é feita pelo CNCS.'}
            </p>
          )}
        </ProgressCard>

        {returned && (
          <Note>
            <strong>A equipa de consultoria devolveu a avaliação.</strong> {returned.body}{' '}
            Ajuste as respostas e volte a submeter.
          </Note>
        )}
        {delegating && (
          <Note>
            {answered < total
              ? 'Abra uma secção e escolha «Ver todas as perguntas» para selecionar as que quer delegar.'
              : 'Não há perguntas por responder para delegar.'}
          </Note>
        )}
        {draft && waiting > 0 && (
          <Note>
            {waiting === 1 ? '1 pergunta delegada ainda não tem resposta.' : `${waiting} perguntas delegadas ainda não têm resposta.`}
            {' '}Aparecem aqui assim que forem respondidas.
          </Note>
        )}
        {!draft && <Note>A avaliação já foi submetida. As respostas já não podem ser alteradas.</Note>}
        {!draft && (
          <Link to="results" relative="path" className="self-start text-sm font-bold text-brand hover:underline">
            {validated ? 'Ver resultados' : 'Ver o estado dos resultados'}
          </Link>
        )}
        {draft && total > 0 && answered === total && <SubmitCard assessmentId={assessment.id} />}

        <ReviewThread assessmentId={assessment.id} controls={assessment.controls} />

        <SectionsTable
          questionnaire={questionnaire}
          questionLink={questionLink}
          sectionLink={(id) => `${assessment.id}/sections/${encodeURIComponent(id)}`}
          current={resume?.section.id}
          startOpen={delegating}
        />
      </div>
      {!inPane && <aside className="flex flex-col gap-4">
        {/* The progress card already counts the answers: this list holds what happens after them (as#36). */}
        <NextSteps title="Depois das suas respostas" steps={[
          {
            id: 'submit',
            label: 'Enviar a avaliação',
            done: !draft,
            // Only while the submit is really unavailable: once every question is answered, SubmitCard offers it.
            hint: draft && answered < total ? 'Fica disponível quando todas as perguntas tiverem resposta.' : undefined,
          },
          {
            id: 'validate',
            label: 'A equipa de consultoria revê as respostas e aprova o plano de ação',
            done: validated,
            // Only once submitted: before that the review has not started. The notifications plugin tells the
            // Designated Officer when the plan is approved (`RoadmapValidated`), so the hint can say so.
            hint: draft ? undefined : 'Não precisa de fazer nada. Recebe um aviso quando o plano de ação estiver aprovado.',
          },
          {
            id: 'plan',
            label: 'Pôr em prática o plano de ação',
            done: false,
            hint: validated ? undefined : 'Fica disponível quando a equipa de consultoria aprovar o plano de ação.',
            // The client reads the plan only once validated (assessment#67): the backend answers 409 before.
            action: validated ? (
              <Link to="roadmap" relative="path" className="text-sm font-bold text-brand hover:underline">Ver plano de ação</Link>
            ) : undefined,
          },
        ]} />
      </aside>}
    </div>
  )
}

/**
 * Every question is answered: the responsible person can submit, after a confirmation, because the answers are
 * frozen from then on. Anyone else (an analyst) is told who submits.
 */
function SubmitCard({ assessmentId }: { assessmentId: string }) {
  const { can } = useHost()
  const toast = useToast()
  const submit = useSubmitAssessment(assessmentId)
  const [confirming, setConfirming] = useState(false)

  if (!can('assessment', 'submit')) {
    return <Note>Todas as perguntas estão respondidas. A pessoa responsável pela organização pode agora enviar a avaliação.</Note>
  }

  const confirm = () => {
    submit.mutateAsync(undefined)
      .then(() => {
        toast.show('Avaliação enviada. A equipa de consultoria vai rever os resultados.', 'success')
        setConfirming(false)
      })
      // The reason shows in the dialog, next to the button that failed (as#36), and in a toast too: the failure
      // reloads the assessment, and if it was submitted elsewhere this card unmounts and takes the dialog with it.
      .catch((error: unknown) => toast.show(errorMessage(error), 'error'))
  }
  const close = (open: boolean) => {
    if (submit.isPending) return
    setConfirming(open)
    if (!open) submit.reset()
  }

  return (
    <Card className="flex flex-wrap items-center justify-between gap-3">
      <p className="min-w-0 flex-1 text-sm">
        Respondeu a todas as perguntas. Pode rever as respostas ou enviar a avaliação.
      </p>
      <Button onClick={() => setConfirming(true)}>Enviar avaliação</Button>
      <Modal open={confirming} onOpenChange={close}
        title="Enviar a avaliação?"
        description="Depois de enviar, as respostas ficam fechadas e já não podem ser alteradas. A equipa de consultoria revê os resultados antes de os partilhar consigo."
        footer={<>
          <Button variant="secondary" disabled={submit.isPending} onClick={() => close(false)}>Cancelar</Button>
          <Button loading={submit.isPending} onClick={confirm}>Enviar</Button>
        </>}
      >
        {submit.isError && (
          <p role="alert" className="rounded-[10px] bg-risk-high px-3.5 py-2.5 text-sm font-semibold text-risk-high-ink">{errorMessage(submit.error)}</p>
        )}
      </Modal>
    </Card>
  )
}

/**
 * The progress summary. While there is a question to open, the whole card is one link to it (Inês's usability
 * change in the prototype), named by `label` so a screen reader does not read the whole card as the link text.
 */
function ProgressCard({ to, label, children }: { to?: string; label: string; children: ReactNode }) {
  if (!to) return <Card className="flex flex-col gap-3">{children}</Card>
  return (
    <Link to={to} aria-label={`Continuar: ${label}`}
      className="group flex items-center gap-4 rounded-[14px] border border-line-soft bg-paper px-5 py-[18px] transition-[border-color,box-shadow] hover:border-brand hover:shadow-[0_2px_10px_rgb(var(--shadow-rgb)/0.06)]">
      <div className="flex min-w-0 flex-1 flex-col gap-3">{children}</div>
      <span className="inline-flex h-10 shrink-0 items-center gap-2 rounded-full bg-brand px-4 text-sm font-bold text-white max-sm:px-3">
        <span className="max-sm:sr-only">Continuar</span><ArrowRight className="size-4 transition-transform group-hover:translate-x-0.5" aria-hidden />
      </span>
    </Link>
  )
}

/**
 * The sections, folded by default (Inês's usability change). Opened, the list starts on the section in progress so the
 * person sees where they are (as#36), and each row opens to its progress and links.
 */
function SectionsTable({ questionnaire, questionLink, sectionLink, current, startOpen }: {
  questionnaire: Questionnaire
  questionLink: (questionId: string) => string
  sectionLink: (sectionId: string) => string
  current?: string
  startOpen: boolean
}) {
  const [open, setOpen] = useState(startOpen)
  // Follows the section in progress until the person picks one, so a later `current` does not leave it stale.
  const [picked, setPicked] = useState<string | null | undefined>(undefined)
  const expanded = picked === undefined ? (current ?? null) : picked
  const { sections, total } = questionnaire
  return (
    <section aria-labelledby="sections-title" className="rounded-[14px] border border-line-soft bg-paper">
      <button type="button" onClick={() => setOpen((o) => !o)} aria-expanded={open} aria-controls="sections-list"
        className="flex w-full items-center gap-3 px-5 py-3.5 text-left">
        <span className="min-w-0 flex-1">
          <span id="sections-title" className="block text-sm font-bold">Perguntas por secção</span>
          <span className="block text-[0.8125rem] text-ink-soft">{sections.length} secções · {total} perguntas</span>
        </span>
        <ChevronDown className={cn('size-4 text-ink-soft transition-transform', open && 'rotate-180')} aria-hidden />
      </button>
      {open && (
        <ul id="sections-list" className="border-t border-line-soft" aria-label="Secções da avaliação">
          {sections.map((section) => {
            const complete = section.answered === section.total
            const isOpen = expanded === section.id
            const panel = `section-${section.id}`
            const first = resumeStep(questionnaire, section.id)
            // Delegated and waiting for an analyst: not "por responder" for the manager (as#4).
            const missing = section.total - section.answered - section.waiting
            return (
              <li key={section.id} className="border-b border-line-soft last:border-b-0">
                <button type="button" onClick={() => setPicked(isOpen ? null : section.id)} aria-expanded={isOpen} aria-controls={panel}
                  className="flex w-full items-center gap-3 px-5 py-3 text-left hover:bg-paper-soft">
                  {complete
                    ? <CheckCircle2 className="size-4 shrink-0 text-brand" role="img" aria-label="Completa" />
                    : <Clock className="size-4 shrink-0 text-muted" role="img" aria-label="Por completar" />}
                  {' '}<span className="min-w-0 flex-1 text-sm font-bold">{section.name}</span>
                  {!complete && (
                    <>{' '}<span className="shrink-0 text-sm font-semibold text-ink-soft max-sm:hidden">
                      {[
                        missing > 0 && `${missing} por responder`,
                        section.waiting > 0 && (section.waiting === 1 ? '1 delegada' : `${section.waiting} delegadas`),
                      ].filter(Boolean).join(' · ')}
                    </span></>
                  )}
                  {' '}<span className="w-12 shrink-0 text-right text-sm font-semibold">{section.answered}/{section.total}</span>
                  <ChevronDown className={cn('size-4 shrink-0 text-ink-soft transition-transform', isOpen && 'rotate-180')} aria-hidden />
                </button>
                {isOpen && (
                  <div id={panel} className="flex flex-col gap-2.5 px-5 pb-4">
                    <ProgressBar value={section.answered} max={section.total} label={`Progresso de ${section.name}`} />
                    <div className="flex flex-wrap gap-x-5 gap-y-1.5">
                      {first && (
                        <Link to={questionLink(first.question.id)} className="text-sm font-bold text-brand hover:underline">
                          {complete ? 'Ver respostas'
                            : missing === 0 ? 'Ver as perguntas delegadas'
                              : missing === 1 ? 'Responder à pergunta que falta' : `Responder às ${missing} que faltam`}{' '}<span className="sr-only">de {section.name}</span>
                        </Link>
                      )}
                      <Link to={sectionLink(section.id)} className="text-sm font-bold text-brand hover:underline">
                        Ver todas as perguntas{' '}<span className="sr-only">de {section.name}</span>
                      </Link>
                    </div>
                  </div>
                )}
              </li>
            )
          })}
        </ul>
      )}
    </section>
  )
}
