import { CheckCircle2, Map as MapIcon } from 'lucide-react'
import { ApiError, useHost } from '@alinha/plugin-sdk'
import { AIBadge, AiUnavailableNotice, Badge, Button, Card, EmptyState, ErrorState, PageHeader, SkeletonRows } from '@alinha/ui'
import {
  inOrder,
  orderNotice,
  PRIORITY_LABEL,
  ROADMAP_NOT_FOUND,
  ROADMAP_UNDER_REVIEW,
  type OrderNotice,
  type Roadmap,
  type RoadmapAction,
} from '../roadmap'
import { useRoadmap, useValidateRoadmap } from '../roadmapQueries'

const problemCode = (error: unknown) => (error instanceof ApiError ? error.problem?.code : undefined)

/**
 * The current roadmap (RF22, US02/US16). The consultant sees the AI's proposed order once it is ready, labelled and
 * with each action's rationale; while it is pending or failed, the catalogue's order with the "AI unavailable" notice.
 * Validating freezes that order. The client's people see the roadmap only after validation (the backend answers 409
 * before), with the AI label kept: the order is the AI's proposal, validated by the consultant.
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
  const notice = orderNotice(roadmap)
  const actions = inOrder(roadmap.actions)
  return (
    <div className="flex max-w-[960px] flex-col gap-4">
      <OrderHeading notice={notice} />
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

/** What order the list is in, and the mandatory AI label (AI Act) when it is the AI's. */
function OrderHeading({ notice }: { notice: OrderNotice }) {
  if (notice === 'ai') {
    return (
      <div className="flex flex-wrap items-center gap-3">
        <AIBadge kind="proposal" />
        <p className="text-sm font-semibold">Ordem proposta pela IA</p>
        <p className="w-full text-sm text-ink-soft">Reveja a ordem e o porquê de cada ação, e valide: só então o cliente vê o plano.</p>
      </div>
    )
  }
  if (notice === 'ai-validated') {
    return (
      <div className="flex flex-wrap items-center gap-3">
        <AIBadge kind="generated" />
        <p className="text-sm font-semibold">Proposta da IA, validada pela consultora</p>
      </div>
    )
  }
  if (notice === 'pending' || notice === 'failed') {
    return (
      <div className="flex flex-col gap-2">
        <AiUnavailableNotice state={notice === 'pending' ? 'pending' : 'unavailable'} />
        <p className="text-sm text-ink-soft">Por agora, as ações seguem a ordem do catálogo.</p>
      </div>
    )
  }
  return null
}

function ValidateBar({ assessmentId }: { assessmentId: string }) {
  const validate = useValidateRoadmap(assessmentId)
  return (
    <div className="flex flex-wrap items-center gap-3">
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
        {action.aiRationale && (
          <p className="text-sm text-ink-soft"><span className="font-semibold">Porquê, segundo a IA: </span>{action.aiRationale}</p>
        )}
      </Card>
    </li>
  )
}
