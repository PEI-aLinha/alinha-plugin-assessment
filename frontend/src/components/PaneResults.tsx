import { ShowMore } from './ShowMore'
import { formatPercent } from '@alinha/plugin-sdk'
import { Badge, ProgressBar } from '@alinha/ui'
import { reasonText } from '../reasons'
import { STATUS_LABEL, type ResultsView } from '../results'

/**
 * The results for the assistant's side pane: one strip with the three figures, the areas as one line each and the
 * missing measures as folded rows (the reason shows when opened). No repeated headings, no explanations.
 */
export function PaneResults({ view, reached, target, label }: {
  view: ResultsView
  reached: string
  target: string
  label: (level: string) => string
}) {
  const percent = Math.round(view.coverage * 100)
  return (
    <div className="flex flex-col gap-3">
      <dl className="grid grid-cols-3 gap-2 rounded-[12px] border border-line-soft bg-paper px-3 py-2.5">
        <div><dt className="text-xs text-muted">Nível atual</dt><dd className="text-sm font-extrabold leading-tight">{reached}</dd></div>
        <div><dt className="text-xs text-muted">Nível pedido</dt><dd className="text-sm font-extrabold leading-tight">{target}</dd></div>
        <div><dt className="text-xs text-muted">Medidas cumpridas</dt><dd className="text-sm font-extrabold leading-tight">{formatPercent(view.coverage)}</dd></div>
        <div className="col-span-3"><ProgressBar value={percent} max={100} label="Medidas cumpridas" /></div>
      </dl>

      <section aria-label="Por área">
        <ul className="divide-y divide-line-soft rounded-[12px] border border-line-soft bg-paper" aria-label="Medidas cumpridas em cada área">
          {view.domains.map((d) => (
            <li key={d.id} className="flex items-center justify-between gap-2 px-3 py-1.5 text-sm">
              <span className="min-w-0 font-bold">{d.name}</span>
              <span className="flex shrink-0 items-center gap-2 font-semibold">
                {d.gaps.length === 0 && <Badge tone="signal">Tudo cumprido</Badge>}
                {d.compliant} de {d.total}
              </span>
            </li>
          ))}
        </ul>
      </section>

      <section aria-label="Medidas por cumprir" className="flex flex-col gap-1.5">
        <h2 className="text-sm font-bold">Falta fazer ({view.gaps.length})</h2>
        {view.gaps.length === 0 ? (
          <p className="text-sm">Todas as medidas avaliadas estão cumpridas.</p>
        ) : (
          <ShowMore items={view.gaps}>{(shown) => (
          <ul className="flex flex-col gap-1" aria-label="Medidas por cumprir">
            {shown.map((gap) => (
              <li key={gap.controlId}>
                <details className="rounded-[10px] border border-line-soft bg-paper px-3 py-1.5">
                  <summary className="cursor-pointer list-none">
                    <span className="block text-sm font-bold leading-snug">{gap.title}</span>
                    <span className="block text-xs text-muted">{gap.domain} · nível {label(gap.level).toLocaleLowerCase('pt-PT')}</span>
                  </summary>
                  <p className="mt-1 text-xs text-ink-soft">
                    {STATUS_LABEL[gap.status]}{gap.reason ? `. ${reasonText(gap.reason, gap.evidenceProviders)}` : ''}
                  </p>
                </details>
              </li>
            ))}
          </ul>
          )}</ShowMore>
        )}
      </section>
    </div>
  )
}
