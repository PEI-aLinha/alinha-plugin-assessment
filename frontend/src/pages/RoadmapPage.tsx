import { useState, type ReactNode } from 'react'
import { CheckCircle2, Map as MapIcon } from 'lucide-react'
import { ApiError, formatDate, useHost, useUserNames } from '@alinha/plugin-sdk'
import { Badge, Button, Card, EmptyState, ErrorState, PageHeader, SkeletonRows } from '@alinha/ui'
import { ProgressModal } from '../components/ProgressModal'
import { inOrder, OWNER_LABEL, PRIORITY_LABEL, RISK_LEVEL_LABEL, STATUS_OPTIONS, ROADMAP_NOT_FOUND, ROADMAP_UNDER_REVIEW, type Roadmap, type RoadmapAction } from '../roadmap'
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
  const { can } = useHost()
  // Only the organization follows up its plan, and only once it is validated.
  const canFollowUp = roadmap.validated === true && can('roadmap', 'progress')
  return (
    <div className="flex max-w-[960px] flex-col gap-4">
      {canValidate && !roadmap.validated && <ValidateBar roadmap={roadmap} />}
      {roadmap.validated && <p className="text-sm text-ink-soft">Roadmap validado pela equipa de consultoria.</p>}
      <ActionList actions={roadmap.actions} editable={canFollowUp} />
    </div>
  )
}

export function ActionList({ actions, editable = false }: { actions: readonly RoadmapAction[]; editable?: boolean }) {
  const { nameOf } = useUserNames(actions.map((a) => a.assigneeId))
  const [editing, setEditing] = useState<string | undefined>()
  if (actions.length === 0) {
    return <Card><p className="text-sm">Não há ações: todas as medidas avaliadas estão cumpridas.</p></Card>
  }
  const edited = actions.find((a) => a.id === editing)
  return (
    <>
      <ol className="flex flex-col gap-2" aria-label="Ações do roadmap">
        {inOrder(actions).map((action, index) => (
          <ActionItem key={action.id} action={action} position={index + 1}
            assignee={action.assigneeId ? nameOf(action.assigneeId) : undefined}
            onEdit={editable ? () => setEditing(action.id) : undefined} />
        ))}
      </ol>
      {edited && <ProgressModal key={edited.id} action={edited} onClose={() => setEditing(undefined)} />}
    </>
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

function ActionItem({ action, position, assignee, onEdit }: {
  action: RoadmapAction
  position: number
  assignee?: string
  onEdit?: () => void
}) {
  const status = STATUS_OPTIONS.find((o) => o.value === action.status)?.label
  return (
    <li>
      <Card className="flex flex-col gap-3">
        <div className="flex flex-wrap items-center gap-3">
          <span className="text-sm font-bold text-ink-soft" aria-hidden>{position}.</span>
          <p className="min-w-0 flex-1 text-sm font-bold">{action.title}</p>
          <Badge tone={action.priority === 'high' ? 'dark' : 'outline'}>{PRIORITY_LABEL[action.priority]}</Badge>
          {status && <Badge tone={action.status === 'done' ? 'signal' : 'neutral'}>{status}</Badge>}
        </div>
        <dl className="grid gap-x-6 gap-y-2 text-sm sm:grid-cols-3">
          <Detail term="Quem trata">{OWNER_LABEL[action.owner] ?? action.owner}</Detail>
          <Detail term="Prazo">{action.dueOn ? formatDate(action.dueOn) : 'Sem prazo'}</Detail>
          <Detail term="Atribuída a">{assignee ?? 'Ninguém'}</Detail>
        </dl>
        {(action.evidence.length > 0 || action.legalReferences.length > 0 || action.linkedRisks.length > 0) && (
          <dl className="flex flex-col gap-2 text-sm">
            {action.evidence.length > 0 && (
              <Detail term="O que comprova que está feito"><Items items={action.evidence} /></Detail>
            )}
            {action.legalReferences.length > 0 && (
              <Detail term="Base legal"><Items items={action.legalReferences} /></Detail>
            )}
            {action.linkedRisks.length > 0 && (
              <Detail term="Riscos que ajuda a reduzir">
                <ul className="flex flex-col gap-1">
                  {action.linkedRisks.map((risk) => (
                    <li key={risk.riskId} className="flex flex-wrap items-center gap-2">
                      <span>{risk.plainLanguage ?? risk.title}</span>
                      <Badge tone={risk.level === 'high' ? 'dark' : 'outline'}>{RISK_LEVEL_LABEL[risk.level]}</Badge>
                    </li>
                  ))}
                </ul>
              </Detail>
            )}
          </dl>
        )}
        {onEdit && (
          <div>
            <Button variant="secondary" aria-label={`Atualizar: ${action.title}`} onClick={onEdit}>Atualizar</Button>
          </div>
        )}
      </Card>
    </li>
  )
}

function Detail({ term, children }: { term: string; children: ReactNode }) {
  return (
    <div>
      <dt className="text-[0.75rem] font-bold uppercase tracking-wide text-muted">{term}</dt>
      <dd className="mt-0.5">{children}</dd>
    </div>
  )
}

function Items({ items }: { items: readonly string[] }) {
  return <ul className="flex flex-col gap-1">{items.map((item) => <li key={item}>{item}</li>)}</ul>
}
