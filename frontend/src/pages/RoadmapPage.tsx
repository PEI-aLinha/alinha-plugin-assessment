import { CheckCircle2, Map as MapIcon } from 'lucide-react'
import { ApiError, useHost } from '@alinha/plugin-sdk'
import { Badge, Button, Card, EmptyState, ErrorState, PageHeader, SkeletonRows } from '@alinha/ui'
import { inOrder, PRIORITY_LABEL, ROADMAP_NOT_FOUND, ROADMAP_UNDER_REVIEW, type Roadmap, type RoadmapAction } from '../roadmap'
import { useRoadmap, useValidateRoadmap } from '../roadmapQueries'

const problemCode = (error: unknown) => (error instanceof ApiError ? error.problem?.code : undefined)

/**
 * The current roadmap (RF22, US02/US16), in the rules' order. The consultant validates it on «Revisão» or here; the client's people see it only after validation (the backend answers 409 before). The AI's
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
        A equipa de consultoria está a rever o roadmap. Aparece aqui depois de ser validado.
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
  return (
    <div className="flex max-w-[960px] flex-col gap-4">
      {canValidate && !roadmap.validated && <ValidateBar roadmap={roadmap} />}
      {roadmap.validated && <p className="text-sm text-ink-soft">Roadmap validado pela equipa de consultoria.</p>}
      <ActionList actions={roadmap.actions} />
    </div>
  )
}

export function ActionList({ actions }: { actions: readonly RoadmapAction[] }) {
  if (actions.length === 0) {
    return <Card><p className="text-sm">Não há ações: todas as medidas avaliadas estão cumpridas.</p></Card>
  }
  return (
    <ol className="flex flex-col gap-2" aria-label="Ações do roadmap">
      {inOrder(actions).map((action, index) => <ActionItem key={action.id} action={action} position={index + 1} />)}
    </ol>
  )
}

/** Validation is what releases results to the client, so it is offered even with no actions (all controls met). */
export function ValidateBar({ roadmap }: { roadmap: Roadmap }) {
  const validate = useValidateRoadmap(roadmap.assessmentId)
  return (
    <div className="flex flex-wrap items-center gap-3">
      <p className="w-full text-sm text-ink-soft">
        {roadmap.actions.length === 0
          ? 'Não há medidas em falta. Confirme as respostas e valide: só então o cliente vê os resultados.'
          : 'Reveja a avaliação e as sugestões da IA e valide: só então o cliente vê os resultados e o plano.'}
      </p>
      <Button icon={<CheckCircle2 className="size-4" aria-hidden />} loading={validate.isPending} onClick={() => validate.mutate(undefined)}>
        Validar avaliação e plano
      </Button>
      {validate.isError && <p role="alert" className="text-sm">Não foi possível validar. Tente de novo.</p>}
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
