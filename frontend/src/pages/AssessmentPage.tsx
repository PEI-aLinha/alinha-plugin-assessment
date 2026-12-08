import { useState, type ReactNode } from 'react'
import { Link } from 'react-router'
import { ArrowRight, CheckCircle2, ChevronDown, Clock } from 'lucide-react'
import { errorMessage, useHost } from '@alinha/plugin-sdk'
import { Badge, Button, Card, ErrorState, Eyebrow, Modal, Note, PageHeader, ProgressBar, SkeletonRows, cn, useToast } from '@alinha/ui'
import { FRAMEWORK, type AssessmentDetail, type AssessmentStatus } from '../api'
import { useAssessmentDetail, useAssessmentList, useDelegations, useSubmitAssessment } from '../assessmentQueries'
import { buildQuestionnaire, CLASSIFICATION_LABEL, openDelegations, resumeStep, type Questionnaire } from '../questionnaire'
import { StartAssessment } from './StartAssessment'

const TITLE = 'Avaliação'

export const STATUS_LABEL: Record<AssessmentStatus, string> = {
  draft: 'Em curso',
  submitted: 'Submetida · a aguardar a consultora',
  evaluated: 'Avaliada · a aguardar validação',
  validated: 'Validada pela consultora',
}

/** The NIS2 assessment: start it, or see the progress per section and continue where the user stopped. */
export function AssessmentPage() {
  const list = useAssessmentList()
  // Newest first (the API sorts by updatedAt): the one the user worked on last.
  const current = list.data?.items.find((a) => a.framework === FRAMEWORK)
  const detail = useAssessmentDetail(current?.id)

  const header = <PageHeader title={TITLE} subtitle="Questionário sobre as práticas de cibersegurança da organização, alinhado com o regime NIS2." />
  if (list.isError) return <>{header}<ErrorState error={list.error} onRetry={() => void list.refetch()} /></>
  if (list.isPending) return <>{header}<SkeletonRows rows={6} label="A carregar a avaliação…" /></>

  if (!current) return <>{header}<StartAssessment /></>

  if (detail.isError) return <>{header}<ErrorState error={detail.error} onRetry={() => void detail.refetch()} /></>
  if (detail.isPending) return <>{header}<SkeletonRows rows={6} label="A carregar a avaliação…" /></>
  return <>{header}<Overview assessment={detail.data} /></>
}

function Overview({ assessment }: { assessment: AssessmentDetail }) {
  const { can } = useHost()
  // While they load (or if they fail) the overview counts as if nothing were delegated: a count, not a decision.
  const delegations = useDelegations(assessment.id, can('assessment', 'delegate'))
  const questionnaire = buildQuestionnaire(assessment, openDelegations(delegations.data))
  const { answered, total } = questionnaire
  const waiting = questionnaire.sections.reduce((n, s) => n + s.waiting, 0)
  const resume = resumeStep(questionnaire)
  const draft = assessment.status === 'draft'
  const cta = !draft ? 'Ver respostas' : answered < total ? 'Responder à próxima pergunta' : 'Rever respostas'
  const questionLink = (questionId: string) => `${assessment.id}/questions/${encodeURIComponent(questionId)}`

  return (
    <div className="flex max-w-[860px] flex-col gap-4">
      <ProgressCard to={resume && questionLink(resume.question.id)} label={cta}>
        <div className="flex flex-wrap items-center justify-between gap-2">
          <Eyebrow>{assessment.catalogueTitle}</Eyebrow>
          <Badge tone={draft ? 'signal' : 'neutral'}>{STATUS_LABEL[assessment.status]}</Badge>
        </div>
        <p className="text-3xl font-extrabold">
          {answered} <span className="text-base font-semibold text-ink-soft">de {total} perguntas respondidas</span>
        </p>
        <ProgressBar value={answered} max={total} label="Progresso da avaliação" />
        <p className="text-sm text-ink-soft">
          {assessment.nis2ClassificationOfficial ? 'Classificação NIS2 oficial (CNCS)' : 'Classificação NIS2 indicativa'}:{' '}
          <strong>{CLASSIFICATION_LABEL[assessment.nis2Classification]}</strong>. Por isso, as perguntas vão até ao
          nível {assessment.maxScaleLevel.label.toLocaleLowerCase('pt-PT')}.
          {!assessment.nis2ClassificationOfficial && ' A classificação oficial é feita pelo CNCS.'}
        </p>
      </ProgressCard>

      {draft && waiting > 0 && (
        <Note>
          {waiting === 1 ? '1 pergunta delegada ainda não tem resposta.' : `${waiting} perguntas delegadas ainda não têm resposta.`}
          {' '}Aparecem aqui assim que forem respondidas.
        </Note>
      )}
      {!draft && <Note>A avaliação já foi submetida. As respostas já não podem ser alteradas.</Note>}
      {!draft && (
        <Link to="results" relative="path" className="self-start text-sm font-bold text-brand hover:underline">
          {assessment.status === 'validated' ? 'Ver resultados' : 'Ver o estado dos resultados'}
        </Link>
      )}
      {draft && total > 0 && answered === total && <SubmitCard assessmentId={assessment.id} />}

      <SectionsTable questionnaire={questionnaire} questionLink={questionLink} sectionLink={(id) => `${assessment.id}/sections/${encodeURIComponent(id)}`} />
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
    return <Note>Todas as perguntas estão respondidas. A pessoa responsável pela organização pode agora submeter a avaliação.</Note>
  }

  const confirm = () => {
    submit.mutateAsync(undefined)
      .then(() => toast.show('Avaliação submetida. A consultora vai rever os resultados.', 'success'))
      .catch((error: unknown) => toast.show(errorMessage(error), 'error'))
      .finally(() => setConfirming(false))
  }

  return (
    <Card className="flex flex-wrap items-center justify-between gap-3">
      <p className="min-w-0 flex-1 text-sm">
        Respondeu a todas as perguntas. Pode rever as respostas ou submeter a avaliação.
      </p>
      <Button onClick={() => setConfirming(true)}>Submeter avaliação</Button>
      <Modal open={confirming} onOpenChange={(open) => { if (!submit.isPending) setConfirming(open) }}
        title="Submeter a avaliação?"
        description="Depois de submeter, as respostas ficam fechadas e já não podem ser alteradas. A consultora revê os resultados antes de os partilhar consigo."
        footer={<>
          <Button variant="secondary" disabled={submit.isPending} onClick={() => setConfirming(false)}>Cancelar</Button>
          <Button loading={submit.isPending} onClick={confirm}>Submeter</Button>
        </>}
      />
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
    <Link to={to} aria-label={label}
      className="group flex items-center gap-4 rounded-[14px] border border-line-soft bg-paper px-5 py-[18px] transition-[border-color,box-shadow] hover:border-brand hover:shadow-[0_2px_10px_rgb(var(--shadow-rgb)/0.06)]">
      <div className="flex min-w-0 flex-1 flex-col gap-3">{children}</div>
      <span className="grid size-10 shrink-0 place-items-center rounded-full bg-brand text-white transition-transform group-hover:translate-x-0.5">
        <ArrowRight className="size-5" aria-hidden />
      </span>
    </Link>
  )
}

/** The sections, collapsed by default (Inês's usability change): each row opens to its progress and link. */
function SectionsTable({ questionnaire, questionLink, sectionLink }: {
  questionnaire: Questionnaire
  questionLink: (questionId: string) => string
  sectionLink: (sectionId: string) => string
}) {
  const [open, setOpen] = useState(false)
  const [expanded, setExpanded] = useState<string | null>(null)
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
                <button type="button" onClick={() => setExpanded(isOpen ? null : section.id)} aria-expanded={isOpen} aria-controls={panel}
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
