import { ClipboardCheck } from 'lucide-react'
import { EmptyState, ErrorState, PageHeader, SkeletonRows } from '@alinha/ui'
import { FRAMEWORK } from '../api'
import { useAssessmentList } from '../assessmentQueries'
import { AiSuggestionsPanel } from '../components/AiSuggestionsPanel'

const header = (
  <PageHeader title="Revisão" subtitle="Reveja a avaliação do cliente e decida o que fazer com as sugestões da IA antes de validar o plano." />
)

/**
 * The consultant's review screen for one client (assessment#8). For now it holds the AI's roadmap suggestions
 * (FR21, FR22). It works on the latest `evaluated` assessment (waiting for the consultant) and, without one, on the
 * latest `validated` one, so the closed suggestions stay readable. The list is newest first.
 */
export function ReviewPage() {
  const list = useAssessmentList()
  const ofFramework = list.data?.items.filter((a) => a.framework === FRAMEWORK) ?? []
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
      <div className="max-w-[960px]">
        <AiSuggestionsPanel assessmentId={current.id} validated={current.status === 'validated'} />
      </div>
    </>
  )
}
