import { ArrowDown, ArrowUp, CheckCircle2 } from 'lucide-react'
import { formatDate } from '@alinha/plugin-sdk'
import { Badge, Button, cn } from '@alinha/ui'
import { OWNER_LABEL, PRIORITY_LABEL, RISK_LEVEL_LABEL, STATUS_OPTIONS, type RoadmapAction } from '../roadmap'

/**
 * One action of the roadmap as a compact row for the assistant's side pane: rank, title and status on top, one meta
 * line below, and everything else (references, owner, evidence, risks, movement) behind «Detalhes».
 */
export function PaneActionRow({ action, position, assignee, showMovement, onEdit }: {
  action: RoadmapAction
  position: number
  assignee?: string
  showMovement: boolean
  onEdit?: () => void
}) {
  const status = STATUS_OPTIONS.find((o) => o.value === (action.status ?? 'todo'))
  const moved = showMovement ? action.baseRank - action.rank : 0
  const hasDetails = action.legalReferences.length > 0 || action.evidence.length > 0 || action.linkedRisks.length > 0 || moved !== 0 || action.proposed
  return (
    <li id={`acao-${action.id}`} tabIndex={-1} className="scroll-mt-14 rounded-[12px] border border-line-soft bg-paper px-3 py-2.5">
      <div className="flex items-start gap-2.5">
        <span className="grid size-7 shrink-0 place-items-center rounded-[8px] bg-paper-soft text-xs font-extrabold text-ink-soft">
          <span className="sr-only">Prioridade </span>{position}
        </span>
        <h3 className="line-clamp-2 min-w-0 flex-1 text-sm font-bold leading-snug">{action.title}</h3>
        {status && (
          <Badge tone={action.status === 'done' ? 'dark' : action.status === 'in-progress' ? 'signal' : 'neutral'}>
            {action.status === 'done' && <CheckCircle2 className="size-3" aria-hidden />}{status.label}
          </Badge>
        )}
      </div>
      <div className="mt-1.5 flex items-center justify-between gap-2 pl-[38px]">
        <p className="min-w-0 text-xs text-muted">
          Prazo {action.dueOn ? formatDate(action.dueOn) : 'sem prazo'} · Atribuída a {assignee ?? 'ninguém'}
        </p>
        {onEdit && (
          <Button variant="secondary" size="sm" className="shrink-0 !px-2.5 !py-1 !text-xs" aria-label={`Atualizar: ${action.title}`} onClick={onEdit}>Atualizar</Button>
        )}
      </div>
      {hasDetails && (
        <details className="mt-1.5 pl-[38px] text-xs text-ink-soft">
          <summary className="cursor-pointer font-semibold text-brand">Detalhes</summary>
          <dl className="mt-1.5 flex flex-col gap-1">
            <div><dt className="inline">Prioridade: </dt><dd className="inline font-semibold">{PRIORITY_LABEL[action.priority]}</dd></div>
            <div><dt className="inline">Quem trata: </dt><dd className="inline font-semibold">{OWNER_LABEL[action.owner] ?? action.owner}</dd></div>
            {action.legalReferences.length > 0 && <div><dt className="inline">Referências: </dt><dd className="inline">{action.legalReferences.join(' · ')}</dd></div>}
            {action.evidence.length > 0 && <div><dt className="inline">Evidência: </dt><dd className="inline">{action.evidence.join('; ')}</dd></div>}
            {moved !== 0 && (
              <div className={cn('inline-flex items-center gap-1 font-bold', moved > 0 ? 'text-brand' : 'text-muted')}>
                {moved > 0 ? <ArrowUp className="size-3" aria-hidden /> : <ArrowDown className="size-3" aria-hidden />}
                {moved > 0 ? `Subiu ${moved}` : `Desceu ${-moved}`} (era #{action.baseRank})
              </div>
            )}
            {action.proposed && <div><Badge tone="outline">Proposta pela consultora</Badge></div>}
          </dl>
          {action.linkedRisks.length > 0 && (
            <ul className="mt-1.5 flex flex-col gap-1" aria-label="Riscos que ajuda a reduzir">
              {action.linkedRisks.map((risk) => (
                <li key={risk.riskId} className="flex items-center justify-between gap-2 rounded-[8px] bg-signal-soft px-2 py-1 font-semibold text-brand">
                  <span className="min-w-0">{risk.plainLanguage ?? risk.title}</span>
                  <Badge tone={risk.level === 'high' ? 'dark' : 'outline'}>{RISK_LEVEL_LABEL[risk.level]}</Badge>
                </li>
              ))}
            </ul>
          )}
        </details>
      )}
    </li>
  )
}
