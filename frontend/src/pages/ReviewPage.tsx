import { ClipboardCheck } from 'lucide-react'
import { Card, EmptyState, ErrorState, PageHeader, SkeletonRows } from '@alinha/ui'
import { ASSESSMENT_FRAMEWORKS } from '../api'
import { useAssessmentDetail, useAssessmentList, useAssessmentResults } from '../assessmentQueries'
import { ActionAssignments } from '../components/ActionAssignments'
import { AiSuggestionsPanel } from '../components/AiSuggestionsPanel'
import { ClientConversation } from '../components/ClientConversation'
import { ClientAnswers } from '../components/ClientAnswers'
import { PageAi, type AiQuestion } from '../components/PageAi'
import { ReturnCard } from '../components/ReturnCard'
import { ReviewThread } from '../components/ReviewThread'
import { TriageCard } from '../components/TriageCard'
import { ValidationCard } from '../components/ValidationCard'
import { useRoadmap } from '../roadmapQueries'
import { Results } from './ResultsPage'
import { ActionList } from './RoadmapPage'

const AI_QUESTIONS: readonly [AiQuestion, ...AiQuestion[]] = [
  { label: 'Resumir o que mudou', question: 'Resume, em poucas frases, o que mudou nesta avaliação do cliente desde a última revisão: respostas novas, resultados e plano de ação.' },
  { label: 'Onde olhar primeiro?', question: 'Nesta avaliação, em que respostas ou áreas devo concentrar a minha revisão antes de validar e porquê?' },
]

const header = (
  <PageHeader title="Revisão" subtitle="Veja os resultados, as respostas e o plano do cliente e valide a avaliação." />
)

/**
 * The consultant's review screen for one client (assessment#8): the engine's results, the client's answers, the roadmap,
 * the AI's suggested order (FR21, FR22) and the validation. It works on the latest `evaluated` assessment (waiting for
 * the consultant) and, without one, on the latest `validated` one. The list is newest first.
 */
export function ReviewPage() {
  const list = useAssessmentList()
  const ofFramework = list.data?.items.filter((a) => ASSESSMENT_FRAMEWORKS.includes(a.framework)) ?? []
  const current = ofFramework.find((a) => a.status === 'evaluated') ?? ofFramework.find((a) => a.status === 'validated')

  if (list.isError) return <>{header}<ErrorState error={list.error} onRetry={() => void list.refetch()} /></>
  if (list.isPending) return <>{header}<SkeletonRows rows={6} label="A carregar a avaliação…" /></>

  if (!current) {
    return (
      <>
        {header}
        <EmptyState icon={<ClipboardCheck className="size-5" aria-hidden />} title="Ainda não há nada para rever">
          A revisão aparece depois de o cliente submeter a avaliação e de os resultados estarem calculados.
        </EmptyState>
      </>
    )
  }

  return (
    <>
      {header}
      <PageAi questions={AI_QUESTIONS} />
      <Review assessmentId={current.id} validated={current.status === 'validated'} />
    </>
  )
}

function Review({ assessmentId, validated }: { assessmentId: string; validated: boolean }) {
  const detail = useAssessmentDetail(assessmentId)
  const results = useAssessmentResults(assessmentId, true)
  const roadmap = useRoadmap()
  // The current roadmap can be of another assessment (a newer reassessment): never validate that one from here.
  const plan = roadmap.data?.assessmentId === assessmentId ? roadmap.data : undefined

  return (
    <div className="flex max-w-[960px] flex-col gap-8">
      {!validated && <TriageCard assessmentId={assessmentId} framework={plan?.framework} />}
      {results.isError && <ErrorState error={results.error} onRetry={() => void results.refetch()} />}
      {results.isPending && <SkeletonRows rows={6} label="A carregar os resultados…" />}
      {results.data && <Results assessment={detail.data} results={results.data} />}

      {detail.isError && <ErrorState error={detail.error} onRetry={() => void detail.refetch()} />}
      {detail.data && <ClientAnswers controls={detail.data.controls} />}

      <section aria-labelledby="plan-title" className="flex flex-col gap-3">
        <h2 id="plan-title" className="text-lg font-bold">Plano de ação</h2>
        {roadmap.isError && <ErrorState error={roadmap.error} onRetry={() => void roadmap.refetch()} />}
        {roadmap.isPending && <SkeletonRows rows={3} label="A carregar o plano…" />}
        {plan && <ActionList actions={plan.actions} />}
      </section>

      {plan && plan.actions.some((a) => a.controlId !== null) && (
        <AiSuggestionsPanel assessmentId={assessmentId} validated={validated} />
      )}

      {detail.data && <ReviewThread assessmentId={assessmentId} controls={detail.data.controls} />}

      {validated && <Card><p className="text-sm font-semibold">Avaliação validada. O cliente já vê os resultados e o plano.</p></Card>}
      {validated && plan && <ActionAssignments actions={plan.actions} />}
      {!validated && <ReturnCard assessmentId={assessmentId} />}
      {!validated && plan && <ValidationCard roadmap={plan} />}

      <ClientConversation validated={validated} />
    </div>
  )
}

