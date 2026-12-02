import { Link } from 'react-router'
import { ClipboardCheck, Hourglass } from 'lucide-react'
import { Badge, Card, EmptyState, ErrorState, Eyebrow, PageHeader, SkeletonRows, StatCard } from '@alinha/ui'
import { FRAMEWORK, type AssessmentDetail } from '../api'
import { useAssessmentDetail, useAssessmentList, useAssessmentResults } from '../assessmentQueries'
import { ProgressBar } from '../components/ProgressBar'
import { buildResults, isBelow, levelLabel, STATUS_LABEL, type AssessmentResults } from '../results'

const header = (
  <PageHeader title="Resultados" subtitle="O nível de cibersegurança da organização e o que falta para chegar ao nível pedido." />
)

/**
 * The client's results (assessment#9, US15): current against target level, per domain, and the list of what is
 * missing. Only after the consultant validated them (assessment#8); before that the page says they are under review
 * and shows no numbers. The levels and statuses are the Compliance Engine's, only grouped here (RNF05).
 */
export function ResultsPage() {
  const list = useAssessmentList()
  const current = list.data?.items.find((a) => a.framework === FRAMEWORK)
  const detail = useAssessmentDetail(current?.id)
  const validated = current?.status === 'validated'
  const results = useAssessmentResults(current?.id, validated)

  if (list.isError) return <>{header}<ErrorState error={list.error} onRetry={() => void list.refetch()} /></>
  if (list.isPending) return <>{header}<SkeletonRows rows={6} label="A carregar os resultados…" /></>

  if (!current || current.status === 'draft') {
    return (
      <>
        {header}
        <EmptyState icon={<ClipboardCheck className="size-5" aria-hidden />} title="Ainda não há resultados"
          action={<Link to=".." relative="path" className="text-sm font-bold text-brand hover:underline">Ir para a avaliação</Link>}>
          Os resultados aparecem depois de a avaliação ser submetida e revista pela consultora.
        </EmptyState>
      </>
    )
  }

  if (!validated) {
    return (
      <>
        {header}
        <EmptyState icon={<Hourglass className="size-5" aria-hidden />} title="Em revisão pelo seu consultor">
          A avaliação foi submetida. A consultora está a rever os resultados e o plano de ação. Não precisa de fazer
          nada: é avisado quando estiverem prontos.
        </EmptyState>
      </>
    )
  }

  if (detail.isError) return <>{header}<ErrorState error={detail.error} onRetry={() => void detail.refetch()} /></>
  if (results.isError) return <>{header}<ErrorState error={results.error} onRetry={() => void results.refetch()} /></>
  if (detail.isPending || results.isPending) return <>{header}<SkeletonRows rows={6} label="A carregar os resultados…" /></>
  return <>{header}<Results assessment={detail.data} results={results.data} /></>
}

function Results({ assessment, results }: { assessment: AssessmentDetail; results: AssessmentResults }) {
  const view = buildResults(results)
  const label = (level: string) => levelLabel(level, assessment)
  const reached = view.currentLevel ? label(view.currentLevel) : 'Nenhum nível atingido'
  const below = isBelow(view.currentLevel, view.targetLevel)

  return (
    <div className="flex max-w-[960px] flex-col gap-6">
      <div className="flex flex-wrap gap-3">
        <StatCard label="Nível atual" value={reached}
          caption={below ? 'Ainda abaixo do nível pedido.' : 'Atinge o nível pedido.'} />
        <StatCard label="Nível pedido" value={label(view.targetLevel)}
          caption="Pela classificação NIS2 da organização." />
        <StatCard label="Medidas cumpridas" value={`${view.coveragePercent}%`}>
          <ProgressBar value={view.coveragePercent} max={100} label="Medidas cumpridas" />
        </StatCard>
      </div>

      <section aria-labelledby="domains-title" className="flex flex-col gap-3">
        <h2 id="domains-title" className="text-lg font-bold">Por área</h2>
        <Card className="overflow-x-auto p-0">
          <table className="w-full text-sm">
            <caption className="sr-only">Nível atual e medidas cumpridas em cada área</caption>
            <thead>
              <tr className="border-b border-line-soft text-left text-ink-soft">
                <th scope="col" className="px-5 py-3 font-semibold">Área</th>
                <th scope="col" className="px-5 py-3 font-semibold">Nível atual</th>
                <th scope="col" className="px-5 py-3 font-semibold">Nível pedido</th>
                <th scope="col" className="px-5 py-3 text-right font-semibold">Medidas cumpridas</th>
              </tr>
            </thead>
            <tbody>
              {view.domains.map((d) => (
                <tr key={d.id} className="border-b border-line-soft last:border-b-0">
                  <th scope="row" className="px-5 py-3 text-left font-bold">{d.name}</th>
                  <td className="px-5 py-3">
                    {d.currentLevel ? label(d.currentLevel) : 'Nenhum'}
                    {/* By its gaps, not its level: an area with no controls at the target level stops at its own
                        highest one, even with everything done (alinha#267). */}
                    {d.gaps.length > 0 && <> <Badge tone="outline">Abaixo</Badge></>}
                  </td>
                  <td className="px-5 py-3">{label(view.targetLevel)}</td>
                  <td className="px-5 py-3 text-right font-semibold">{d.compliant} de {d.total}</td>
                </tr>
              ))}
            </tbody>
          </table>
        </Card>
      </section>

      <section aria-labelledby="gaps-title" className="flex flex-col gap-3">
        <h2 id="gaps-title" className="text-lg font-bold">O que falta fazer</h2>
        {view.gaps.length === 0 ? (
          <Card><p className="text-sm">Todas as medidas avaliadas estão cumpridas.</p></Card>
        ) : (
          <ul className="flex flex-col gap-2" aria-label="Medidas por cumprir">
            {view.gaps.map((gap) => (
              <li key={gap.controlId}>
                <Card className="flex flex-wrap items-center gap-3">
                  <div className="min-w-0 flex-1">
                    <Eyebrow>{gap.domain} · nível {label(gap.level).toLocaleLowerCase('pt-PT')}</Eyebrow>
                    <p className="mt-1 text-sm font-bold">{gap.title}</p>
                  </div>
                  <Badge tone={gap.status === 'gap' ? 'dark' : 'signal'}>{STATUS_LABEL[gap.status]}</Badge>
                </Card>
              </li>
            ))}
          </ul>
        )}
      </section>
    </div>
  )
}
