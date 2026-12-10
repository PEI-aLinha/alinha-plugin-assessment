import { useEffect, useRef } from 'react'
import { Link, useLocation, useParams } from 'react-router'
import { ArrowLeft, ChevronRight } from 'lucide-react'
import { useHost, useUserNames } from '@alinha/plugin-sdk'
import { Badge, EmptyState, ErrorState, PageHeader, ProgressBar, SkeletonRows } from '@alinha/ui'
import { useAssessmentDetail, useDelegations } from '../assessmentQueries'
import { ANSWER_LABEL, buildQuestionnaire, openDelegations } from '../questionnaire'
import { VerificationBadge } from './Verification'

/** Paths relative to this page (`…/assessment/:assessmentId/sections/:sectionId`). */
const OVERVIEW = '../../..'
const questionLink = (questionId: string) => `../../questions/${encodeURIComponent(questionId)}`

/** What a question page passes back, so the list can put the focus on the question the person left. */
export interface SectionReturn {
  fromQuestion?: string
}

/**
 * One section of the assessment (as#34): every question with its answer or "Por responder", each a link to the
 * question. With hundreds of questions this is how someone finds one to review without going one by one.
 */
export function SectionPage() {
  const { assessmentId = '', sectionId = '' } = useParams()
  const { can } = useHost()
  const detail = useAssessmentDetail(assessmentId)
  const delegations = useDelegations(assessmentId, can('assessment', 'delegate'))
  // Who has each question still open (as#4), named on its row.
  const assignees = new Map((delegations.data ?? []).filter((d) => d.status === 'open').map((d) => [d.questionId, d.assigneeId]))
  const { nameOf } = useUserNames([...assignees.values()])
  const back = (
    <Link to={OVERVIEW} relative="path" className="-mb-4 inline-flex items-center gap-1.5 text-[0.8125rem] font-bold text-brand hover:underline">
      <ArrowLeft className="size-4" aria-hidden /><span className="sr-only">Voltar à</span>{' '}Avaliação
    </Link>
  )

  if (detail.isError) return <>{back}<ErrorState error={detail.error} onRetry={() => void detail.refetch()} /></>
  if (detail.isPending) return <SkeletonRows rows={6} label="A carregar a secção…" />

  const questionnaire = buildQuestionnaire(detail.data, openDelegations(delegations.data))
  const section = questionnaire.sections.find((s) => s.id === sectionId)
  if (!section) {
    return (
      <EmptyState headingLevel={1} title="Secção não encontrada">
        <Link to={OVERVIEW} relative="path" className="font-bold text-brand hover:underline">Voltar à avaliação</Link>
      </EmptyState>
    )
  }
  const steps = questionnaire.steps.filter((s) => s.section.id === section.id)

  return (
    <>
      {back}
      <PageHeader title={section.name} subtitle={detail.data.catalogueTitle} />
      <div className="flex max-w-[860px] flex-col gap-4">
        <div className="flex flex-col gap-2">
          <p className="text-[0.9375rem] font-semibold text-ink-soft">{section.answered} de {section.total} perguntas respondidas</p>
          <ProgressBar value={section.answered} max={section.total} label={`Progresso de ${section.name}`} />
        </div>
        <QuestionList label={`Perguntas de ${section.name}`} steps={steps}
          waitingOn={(questionId) => { const who = assignees.get(questionId); return who && nameOf(who) }} />
      </div>
    </>
  )
}

function QuestionList({ label, steps, waitingOn }: {
  label: string
  steps: ReturnType<typeof buildQuestionnaire>['steps']
  /** The name of the analyst a question is delegated to, while it is open. */
  waitingOn: (questionId: string) => string | undefined
}) {
  const { state } = useLocation() as { state: SectionReturn | null }
  const returning = useRef<HTMLAnchorElement>(null)
  // Coming back from a question: the focus goes to its row, not to the top of the page.
  useEffect(() => { returning.current?.focus() }, [])

  return (
    <ol aria-label={label} className="overflow-hidden rounded-[14px] border border-line-soft bg-paper">
      {steps.map(({ question, control, waiting }, index) => (
        <li key={question.id} className="border-b border-line-soft last:border-b-0">
          <Link to={questionLink(question.id)} relative="path" ref={state?.fromQuestion === question.id ? returning : undefined}
            className="group flex items-center gap-4 px-5 py-4 hover:bg-paper-soft focus-visible:outline-offset-[-2px]">
            <span className="min-w-0 flex-1">
              <span className="block text-[0.75rem] font-bold uppercase tracking-wide text-muted">Pergunta {index + 1}{control.technical && ' · técnica'}</span>
              <span className="mt-0.5 block text-[0.9375rem] font-semibold text-ink">{question.text}</span>
            </span>
            <VerificationBadge verification={question.verification} answer={question.answer} />
            {question.answer
              ? <Badge tone="signal">{ANSWER_LABEL[question.answer]}</Badge>
              : waiting
                ? <Badge tone="outline">Delegada a {waitingOn(question.id)}</Badge>
                : <Badge tone="outline">Por responder</Badge>}
            <ChevronRight className="size-4 shrink-0 text-ink-soft transition-transform group-hover:translate-x-0.5" aria-hidden />
          </Link>
        </li>
      ))}
    </ol>
  )
}
