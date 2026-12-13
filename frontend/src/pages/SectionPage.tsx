import { useState } from 'react'
import { Link, useParams } from 'react-router'
import { ArrowLeft } from 'lucide-react'
import { useHost, useUserNames } from '@alinha/plugin-sdk'
import { EmptyState, ErrorState, Note, PageHeader, ProgressBar, SkeletonRows } from '@alinha/ui'
import { useAssessmentDetail, useDelegations } from '../assessmentQueries'
import { buildQuestionnaire, openDelegations } from '../questionnaire'
import { PageAi } from '../components/PageAi'
import { BulkDelegation } from './BulkDelegation'
import { QuestionList } from './QuestionList'

/** Relative to this page (`…/assessment/:assessmentId/sections/:sectionId`). */
const OVERVIEW = '../../..'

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
  const [picked, setPicked] = useState<ReadonlySet<string>>(new Set())
  const back = (
    <Link to={OVERVIEW} relative="path" className="-mb-4 inline-flex items-center gap-1.5 text-[0.8125rem] font-bold text-brand hover:underline">
      <ArrowLeft className="size-4" aria-hidden /><span className="sr-only">Voltar à</span>{' '}Avaliação
    </Link>
  )

  // A failed re-read keeps what is on screen, and with it an open dialog and what it has to say.
  if (detail.isError && !detail.data) return <>{back}<ErrorState error={detail.error} onRetry={() => void detail.refetch()} /></>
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
  // Several can be delegated only on a draft, and once it is known who already has each question: without that, a
  // delegated one would look free and change hands unnoticed.
  const delegating = can('assessment', 'delegate') && detail.data.status === 'draft'
  const selectable = delegating && delegations.data ? steps.filter((s) => !s.question.answer).map((s) => s.question.id) : []
  // A question answered meanwhile drops out of the selection.
  const selected = selectable.filter((id) => picked.has(id))
  const toggle = (id: string) => setPicked((old) => new Set(old.has(id) ? [...old].filter((q) => q !== id) : [...old, id]))

  return (
    <>
      {back}
      <PageHeader title={section.name} subtitle={detail.data.catalogueTitle} />
      <PageAi questions={[
        { label: 'Explicar esta secção', question: `Explica-me, em linguagem simples, o que pergunta a secção «${section.name}» da avaliação e porque é importante para a minha organização.` },
        { label: 'Como responder?', question: `Que dicas me dás para responder com confiança às perguntas da secção «${section.name}»?` },
      ]} />
      <div className="flex max-w-[860px] flex-col gap-4">
        <div className="flex flex-col gap-2">
          <p className="text-[0.9375rem] font-semibold text-ink-soft">{section.answered} de {section.total} perguntas respondidas</p>
          <ProgressBar value={section.answered} max={section.total} label={`Progresso de ${section.name}`} />
        </div>
        {delegating && delegations.isError && !delegations.data && (
          <Note>Não é possível delegar várias perguntas agora: não foi possível saber quais já estão delegadas.</Note>
        )}
        {/* Mounted even with nothing left to pick: its dialog may still be saying what went wrong. */}
        {can('assessment', 'delegate') && delegations.data && (
          <BulkDelegation assessmentId={assessmentId} selected={selected} selectable={selectable}
            delegated={new Set(assignees.keys())} onSelect={(ids) => setPicked(new Set(ids))} />
        )}
        <QuestionList label={`Perguntas de ${section.name}`} steps={steps}
          selection={selectable.length > 0 ? { selected: picked, onToggle: toggle } : undefined}
          waitingOn={(questionId) => { const who = assignees.get(questionId); return who && nameOf(who) }} />
      </div>
    </>
  )
}
