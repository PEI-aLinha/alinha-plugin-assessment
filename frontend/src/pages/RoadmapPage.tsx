import { CheckCircle2, Map as MapIcon } from 'lucide-react'
import { ApiError, useHost } from '@alinha/plugin-sdk'
import { Badge, Button, Card, EmptyState, ErrorState, PageHeader, SkeletonRows } from '@alinha/ui'
import { inOrder, PRIORITY_LABEL, ROADMAP_NOT_FOUND, ROADMAP_UNDER_REVIEW, type Roadmap, type RoadmapAction } from '../roadmap'
import { useRoadmap, useValidateRoadmap } from '../roadmapQueries'

const problemCode = (error: unknown) => (error instanceof ApiError ? error.problem?.code : undefined)

/**
 * The current roadmap (RF22, US02/US16), in the rules' order. The consultant validates it here, after reviewing the AI's
 * suggestions on «Revisão»; the client's people see it only after validation (the backend answers 409 before). The AI's
 * suggested order is never shown here: what the consultant accepted appears, labelled, on the client's results.
 */
export function RoadmapPage() {
  const { can } = useHost()
  const roadmap = useRoadmap()
  const header = <PageHeader title="Roadmap" subtitle="As ações para fechar as falhas da avaliação, pela ordem a seguir." />

  if (roadmap.isPending) return <>{header}<SkeletonRows rows={5} label="A carregar o roadmap…" /></>
  if (roadmap.isError) {
    const code = problemCode(roadmap.error)
    if (code === ROADMAP_UNDER_REVIEW) {
      return <>{header}<EmptyState icon={<MapIcon className="size-5" aria-hidden />} title="Em revisão">
        A consultora está a rever o roadmap. Aparece aqui depois de ser validado.
      </EmptyState></>
    }
    if (code === ROADMAP_NOT_FOUND) {
      return <>{header}<EmptyState icon={<MapIcon className="size-5" aria-hidden />} title="Ainda não há roadmap">
        O roadmap é preparado quando a avaliação é submetida.
      </EmptyState></>
    }
    return <>{header}<ErrorState error={roadmap.error} onRetry={() => void roadmap.refetch()} /></>
  }
  return <>{header}<RoadmapView roadmap={roadmap.data} canValidate={can('assessment', 'review')} /></>
}

function RoadmapView({ roadmap, canValidate }: { roadmap: Roadmap; canValidate: boolean }) {
  const actions = inOrder(roadmap.actions)
  return (
    <div className="flex max-w-[960px] flex-col gap-4">
      {canValidate && !roadmap.validated && actions.length > 0 && <ValidateBar assessmentId={roadmap.assessmentId} />}
      {roadmap.validated && <p className="text-sm text-ink-soft">Roadmap validado pela consultora.</p>}
      {actions.length === 0 ? (
        <Card><p className="text-sm">Não há ações: todas as medidas avaliadas estão cumpridas.</p></Card>
      ) : (
        <ol className="flex flex-col gap-2" aria-label="Ações do roadmap">
          {actions.map((action, index) => <ActionItem key={action.id} action={action} position={index + 1} />)}
        </ol>
      )}
    </div>
  )
}

function ValidateBar({ assessmentId }: { assessmentId: string }) {
  const validate = useValidateRoadmap(assessmentId)
  return (
    <div className="flex flex-wrap items-center gap-3">
      <p className="w-full text-sm text-ink-soft">Reveja as sugestões da IA em «Revisão» e valide: só então o cliente vê o plano.</p>
      <Button icon={<CheckCircle2 className="size-4" aria-hidden />} loading={validate.isPending} onClick={() => validate.mutate(undefined)}>
        Validar roadmap
      </Button>
      {validate.isError && <p role="alert" className="text-sm">Não foi possível validar o roadmap. Tente de novo.</p>}
    </div>
  )
}

function ActionItem({ action, position }: { action: RoadmapAction; position: number }) {
  return (
    <li>
      <Card className="flex flex-col gap-2">
        <div className="flex flex-wrap items-center gap-3">
          <span className="text-sm font-bold text-ink-soft" aria-hidden>{position}.</span>
          <p className="min-w-0 flex-1 text-sm font-bold">{action.title}</p>
          <Badge tone={action.priority === 'high' ? 'dark' : 'outline'}>{PRIORITY_LABEL[action.priority]}</Badge>
        </div>
      </Card>
    </li>
  )
}
