import { useState, type ReactNode } from 'react'
import { ArrowDown, ArrowUp, CheckCircle2, Grid3x3, Map as MapIcon } from 'lucide-react'
import { Link } from 'react-router'
import { ApiError, formatDate, useHost, useUserNames } from '@alinha/plugin-sdk'
import { Badge, Button, Card, EmptyState, ErrorState, Note, PageHeader, SkeletonRows, cn, usePaneMode } from '@alinha/ui'
import { PaneActionRow } from '../components/PaneActionRow'
import { ShowMore } from '../components/ShowMore'
import { PageAi, type AiQuestion } from '../components/PageAi'
import { ProgressModal } from '../components/ProgressModal'
import { RoadmapMap } from '../components/RoadmapMap'
import { TalkToTeam } from '../components/TalkToTeam'
import { TeamMessage } from '../components/TeamMessage'
import { inOrder, OWNER_LABEL, PRIORITY_LABEL, RISK_LEVEL_LABEL, STATUS_OPTIONS, ROADMAP_NOT_FOUND, ROADMAP_UNDER_REVIEW, type Roadmap, type RoadmapAction } from '../roadmap'
import { useRoadmap } from '../roadmapQueries'

const AI_QUESTIONS: readonly [AiQuestion, ...AiQuestion[]] = [
  { label: 'Explicar o roadmap com IA', question: 'Explica-me, em poucas frases e em linguagem simples, o que diz o roadmap da minha organização e porque é que as ações estão por esta ordem.' },
  { label: 'Por onde começo?', question: 'Das ações do roadmap que ainda não estão feitas, por qual devo começar esta semana e porquê?' },
]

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
      return <>{header}<EmptyState icon={<MapIcon className="size-5" aria-hidden />} title="Em revisão" action={<TalkToTeam />}>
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
  // Only a validated roadmap: nothing AI-worded reaches the client before the consultant has approved the plan.
  return <>{header}{roadmap.data.validated && roadmap.data.actions.length > 0 && <PageAi questions={AI_QUESTIONS} />}<RoadmapView roadmap={roadmap.data} canValidate={can('assessment', 'review')} /></>
}

function RoadmapView({ roadmap, canValidate }: { roadmap: Roadmap; canValidate: boolean }) {
  const { can } = useHost()
  // Only the organization follows up its plan, and only once it is validated.
  const canFollowUp = roadmap.validated === true && can('roadmap', 'progress')
  const inPane = usePaneMode()
  const done = roadmap.actions.filter((a) => a.status === 'done').length
  const today = new Date().toLocaleDateString('sv-SE')
  const late = roadmap.actions.filter((a) => a.status !== 'done' && a.dueOn && a.dueOn.slice(0, 10) < today).length
  return (
    <div className={cn('flex flex-col', inPane ? 'gap-2.5' : 'gap-4')}>
      {inPane && roadmap.validated && (
        <p className="text-sm font-semibold">{done} de {roadmap.actions.length} ações feitas{late > 0 && ` · ${late} em atraso`}</p>
      )}
      {roadmap.validated ? (
        <Note><span>Roadmap validado pela equipa de consultoria.</span> <span>{done} de {roadmap.actions.length} ações feitas.</span></Note>
      ) : (
        <div role="note" className="flex flex-wrap items-center gap-3 rounded-[14px] border border-line-soft bg-paper-soft px-4 py-3">
          <span className="text-sm text-ink-soft">
            {canValidate
              ? <>A validação faz-se num só sítio: <Link to="../review" relative="path" className="font-bold text-brand hover:underline">Revisão</Link>.</>
              : 'A prioridade final é validada pela equipa de consultoria.'}
          </span>
        </div>
      )}
      {roadmap.validated && <TeamMessage note={roadmap.note} />}
      {!inPane && <h2 className="text-lg font-extrabold">{roadmap.validated ? 'Roadmap validado' : 'Roadmap sugerido'}</h2>}
      {!inPane && roadmap.actions.length > 0 && <RoadmapMap actions={inOrder(roadmap.actions)} />}
      <ActionList actions={roadmap.actions} editable={canFollowUp} showMovement={canValidate} />
    </div>
  )
}

/** In the side pane a long list shows its first rows and a «Mostrar mais»; on the full page it shows everything. */
function ShowMoreIf({ on, items, children }: { on: boolean; items: readonly RoadmapAction[]; children: (shown: readonly RoadmapAction[]) => ReactNode }) {
  return on ? <ShowMore items={items}>{children}</ShowMore> : <>{children(items)}</>
}

export function ActionList({ actions, editable = false, showMovement = false }: { actions: readonly RoadmapAction[]; editable?: boolean; showMovement?: boolean }) {
  const { nameOf } = useUserNames(actions.map((a) => a.assigneeId))
  const [editing, setEditing] = useState<string | undefined>()
  const inPane = usePaneMode()
  const Row = inPane ? PaneActionRow : ActionItem
  if (actions.length === 0) {
    return <Card><p className="text-sm">Não há ações: todas as medidas avaliadas estão cumpridas.</p></Card>
  }
  const edited = actions.find((a) => a.id === editing)
  const ordered = inOrder(actions)
  return (
    <>
      <ShowMoreIf on={inPane} items={ordered}>{(shown) => (
        <ol className={cn('flex flex-col', inPane ? 'rounded-[12px] border border-line-soft bg-paper px-3' : 'gap-2.5')} aria-label="Ações do roadmap">
          {shown.map((action) => (
            <Row key={action.id} action={action} position={ordered.indexOf(action) + 1}
              assignee={action.assigneeId ? nameOf(action.assigneeId) : undefined} showMovement={showMovement}
              onEdit={editable ? () => setEditing(action.id) : undefined} />
          ))}
        </ol>
      )}</ShowMoreIf>
      {edited && <ProgressModal key={edited.id} action={edited} onClose={() => setEditing(undefined)} />}
    </>
  )
}

function ActionItem({ action, position, assignee, showMovement, onEdit }: {
  action: RoadmapAction
  position: number
  assignee?: string
  showMovement: boolean
  onEdit?: () => void
}) {
  const status = STATUS_OPTIONS.find((o) => o.value === (action.status ?? 'todo'))
  // How far the risks moved it, so the consultant sees why it sits where it does.
  const moved = showMovement ? action.baseRank - action.rank : 0
  const topRisk = action.linkedRisks[0]
  return (
    <li id={`acao-${action.id}`} tabIndex={-1}
      className={cn('flex scroll-mt-14 gap-4 rounded-[16px] border bg-paper px-5 py-4 max-md:flex-col max-md:gap-3 md:scroll-mt-0', topRisk ? 'border-brand/40' : 'border-line-soft')}>
      <div className="flex shrink-0 items-start gap-2">
        <span className="grid size-9 place-items-center rounded-[10px] bg-paper-soft text-sm font-extrabold text-ink-soft">
          <span className="sr-only">Prioridade </span>{position}
        </span>
        {moved !== 0 && (
          <span className="mt-0.5 flex flex-col text-xs font-bold leading-tight">
            <span className={cn('inline-flex items-center', moved > 0 ? 'text-brand' : 'text-muted')} aria-hidden>
              {moved > 0 ? <ArrowUp className="size-3.5" aria-hidden /> : <ArrowDown className="size-3.5" aria-hidden />}{Math.abs(moved)}
            </span>
            <span className="font-semibold text-muted line-through" aria-hidden>era #{action.baseRank}</span>
            <span className="sr-only">{moved > 0 ? `Subiu ${moved} posições: era a ${action.baseRank}.ª` : `Desceu ${-moved} posições: era a ${action.baseRank}.ª`}</span>
          </span>
        )}
      </div>
      <div className="min-w-0 flex-1">
        <div className="flex flex-wrap items-start justify-between gap-2">
          <h3 className="text-base font-bold">{action.title}</h3>
          <div className="flex flex-wrap gap-1.5">
            <Badge tone={action.priority === 'high' ? 'dark' : 'outline'}>{PRIORITY_LABEL[action.priority]}</Badge>
            {status && (
              <Badge tone={action.status === 'done' ? 'dark' : action.status === 'in-progress' ? 'signal' : 'neutral'}>
                {action.status === 'done' && <CheckCircle2 className="mr-1 size-3.5" aria-hidden />}{status.label}
              </Badge>
            )}
          </div>
        </div>
        {action.legalReferences.length > 0 && <p className="mt-1 text-sm text-ink-soft">{action.legalReferences.join(' · ')}</p>}
        <dl className="mt-2 flex flex-wrap gap-x-5 gap-y-1 text-xs text-muted">
          <div><dt className="inline">Quem trata: </dt><dd className="inline font-semibold text-ink-soft">{OWNER_LABEL[action.owner] ?? action.owner}</dd></div>
          <div><dt className="inline">Prazo: </dt><dd className="inline font-semibold text-ink-soft">{action.dueOn ? formatDate(action.dueOn) : 'Sem prazo'}</dd></div>
          <div><dt className="inline">Atribuída a: </dt><dd className="inline font-semibold text-ink-soft">{assignee ?? 'Ninguém'}</dd></div>
          {action.evidence.length > 0 && (
            <div><dt className="inline">Evidência: </dt><dd className="inline font-semibold text-ink-soft">{action.evidence.join('; ')}</dd></div>
          )}
        </dl>
        {action.linkedRisks.length > 0 && (
          <ul className="mt-2.5 flex flex-col gap-1.5" aria-label="Riscos que ajuda a reduzir">
            {action.linkedRisks.map((risk) => (
              <li key={risk.riskId} className="inline-flex flex-wrap items-center gap-1.5 self-start rounded-[8px] bg-signal-soft px-2.5 py-1.5 text-sm font-semibold text-brand">
                <Grid3x3 className="size-4" aria-hidden />
                <span>{risk.plainLanguage ?? risk.title}</span>
                <Badge tone={risk.level === 'high' ? 'dark' : 'outline'}>{RISK_LEVEL_LABEL[risk.level]}</Badge>
              </li>
            ))}
          </ul>
        )}
        {action.proposed && <div className="mt-2"><Badge tone="outline">Proposta pela consultora</Badge></div>}
        {onEdit && (
          <div className="mt-3">
            <Button variant="secondary" aria-label={`Atualizar: ${action.title}`} onClick={onEdit}>Atualizar</Button>
          </div>
        )}
      </div>
    </li>
  )
}
