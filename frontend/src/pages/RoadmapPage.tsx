import { Map as MapIcon } from 'lucide-react'
import { Link } from 'react-router'
import { ApiError, formatDate, useHost } from '@alinha/plugin-sdk'
import { Badge, Card, EmptyState, ErrorState, PageHeader, SkeletonRows } from '@alinha/ui'
import { inOrder, OWNER_LABEL, PRIORITY_LABEL, ROADMAP_NOT_FOUND, ROADMAP_UNDER_REVIEW, type Roadmap, type RoadmapAction } from '../roadmap'
import { TalkToTeam } from '../components/TalkToTeam'
import { TeamMessage } from '../components/TeamMessage'
import { useRoadmap } from '../roadmapQueries'

const problemCode = (error: unknown) => (error instanceof ApiError ? error.problem?.code : undefined)

/**
 * The current roadmap (RF22, US02/US16), in the rules' order. The consultant validates it only on «Revisão»; the client's people see it only after validation (the backend answers 409 before). The AI's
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
        <span className="mt-4 flex justify-center"><TalkToTeam /></span>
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
      {canValidate && !roadmap.validated && (
        <p className="text-sm text-ink-soft">
          A validação faz-se num só sítio: <Link to="../review" relative="path" className="font-bold text-brand hover:underline">Revisão</Link>.
        </p>
      )}
      {roadmap.validated && <p className="text-sm text-ink-soft">Roadmap validado pela equipa de consultoria.</p>}
      {roadmap.validated && <TeamMessage note={roadmap.note} />}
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

function ActionItem({ action, position }: { action: RoadmapAction; position: number }) {
  return (
    <li>
      <Card className="flex flex-col gap-2">
        <div className="flex flex-wrap items-center gap-3">
          <span className="text-sm font-bold text-ink-soft" aria-hidden>{position}.</span>
          <p className="min-w-0 flex-1 text-sm font-bold">{action.title}</p>
          <Badge tone={action.priority === 'high' ? 'dark' : 'outline'}>{PRIORITY_LABEL[action.priority]}</Badge>
        </div>
        {(action.owner || action.dueOn) && (
          <p className="pl-7 text-xs text-ink-soft">
            {action.owner && <>Responsável: {OWNER_LABEL[action.owner] ?? action.owner}</>}
            {action.owner && action.dueOn && ' · '}
            {action.dueOn && <>Prazo: {formatDate(action.dueOn)}</>}
          </p>
        )}
      </Card>
    </li>
  )
}
