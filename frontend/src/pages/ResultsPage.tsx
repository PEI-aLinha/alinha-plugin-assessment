import { Link } from 'react-router'
import { ClipboardCheck, Hourglass } from 'lucide-react'
import { formatPercent } from '@alinha/plugin-sdk'
import { Badge, Card, EmptyState, ErrorState, Eyebrow, PageHeader, ProgressBar, SkeletonRows, StatCard, usePaneMode } from '@alinha/ui'
import { ASSESSMENT_FRAMEWORKS, type AssessmentDetail } from '../api'
import { useAssessmentDetail, useAssessmentList, useAssessmentResults } from '../assessmentQueries'
import { PageAi, type AiQuestion } from '../components/PageAi'
import { TalkToTeam } from '../components/TalkToTeam'
import { TeamMessage } from '../components/TeamMessage'
import { useRoadmap } from '../roadmapQueries'
import { ApprovedAiPriorities } from '../components/ApprovedAiPriorities'
import { PaneResults } from '../components/PaneResults'
import { CurrentState } from '../components/CurrentState'
import { reasonText } from '../reasons'
import { buildResults, levelLabel, STATUS_LABEL, type AssessmentResults } from '../results'

const header = (
  <PageHeader title="Resultados" subtitle="O nível de cibersegurança da organização e o que falta para chegar ao nível pedido." />
)

const AI_QUESTIONS: readonly [AiQuestion, ...AiQuestion[]] = [
  { label: 'Explicar os resultados com IA', question: 'Explica-me, em poucas frases e em linguagem simples, o nível de cibersegurança que a minha organização atingiu e o que falta para chegar ao nível pedido.' },
  { label: 'O que falta mais?', question: 'Em que áreas da avaliação a minha organização tem mais medidas por cumprir e o que isso significa na prática?' },
]

/**
 * The client's results (assessment#9, US15): current against target level, the controls met per area, and the list of
 * what is missing. Only after the consultant validated them (assessment#8); before that the page says they are under
 * review and shows no numbers. The levels and statuses are the Compliance Engine's, only grouped here (RNF05). After
 * them, the AI suggestions the consultant accepted, if any (FR22).
 */
export function ResultsPage() {
  const list = useAssessmentList()
  const ofFramework = list.data?.items.filter((a) => ASSESSMENT_FRAMEWORKS.includes(a.framework)) ?? []
  // The latest validated one: a newer draft (a reassessment) never hides results the client already has. Without
  // one, the latest submitted one, so a newer draft never hides one under review either. The list is newest first.
  const current = ofFramework.find((a) => a.status === 'validated')
    ?? ofFramework.find((a) => a.status !== 'draft')
    ?? ofFramework[0]
  const validated = current?.status === 'validated'
  // Neither is asked for before validation: no numbers reach the page until then.
  const detail = useAssessmentDetail(validated ? current.id : undefined)
  const results = useAssessmentResults(current?.id, validated)

  if (list.isError) return <>{header}<ErrorState error={list.error} onRetry={() => void list.refetch()} /></>
  if (list.isPending) return <>{header}<SkeletonRows rows={6} label="A carregar os resultados…" /></>

  if (!current || current.status === 'draft') {
    return (
      <>
        {header}
        <EmptyState icon={<ClipboardCheck className="size-5" aria-hidden />} title="Ainda não há resultados"
          action={<Link to=".." relative="path" className="text-sm font-bold text-brand hover:underline">Ir para a avaliação</Link>}>
          Os resultados aparecem depois de a avaliação ser submetida e validada.
        </EmptyState>
      </>
    )
  }

  if (!validated) {
    return (
      <>
        {header}
        <EmptyState icon={<Hourglass className="size-5" aria-hidden />} title="Em revisão" action={<TalkToTeam />}>
          A avaliação foi submetida e os resultados e o plano de ação estão a ser revistos. Não precisa de fazer nada:
          os resultados aparecem aqui depois de serem validados.
        </EmptyState>
      </>
    )
  }

  // The detail only gives the catalogue's level labels: without it the NIS2 names show, so it never blocks the page.
  if (results.isError) return <>{header}<ErrorState error={results.error} onRetry={() => void results.refetch()} /></>
  if (results.isPending) return <>{header}<SkeletonRows rows={6} label="A carregar os resultados…" /></>
  return (
    <>
      {header}
      <PageAi questions={AI_QUESTIONS} />
      <ValidatedNote assessmentId={current.id} />
      <Results assessment={detail.data} results={results.data} />
      <div className="mt-6 max-w-[960px]"><ApprovedAiPriorities assessmentId={current.id} /></div>
    </>
  )
}

export function Results({ assessment, results }: { assessment: AssessmentDetail | undefined; results: AssessmentResults }) {
  const view = buildResults(results)
  const label = (level: string) => levelLabel(level, assessment)
  const reached = view.currentLevel ? label(view.currentLevel) : 'Nenhum nível atingido'
  const percent = Math.round(view.coverage * 100)
  const inPane = usePaneMode()

  if (inPane) {
    return (
      <div className="flex flex-col gap-3">
        <PaneResults view={view} reached={reached} target={label(view.targetLevel)} label={label} />
        <CurrentState changes={results.liveState?.controls ?? []} />
      </div>
    )
  }
  return (
    <div className="flex max-w-[960px] flex-col gap-6">
      <div className="flex flex-wrap gap-3">
        <StatCard label="Nível atual" value={reached}
          caption={view.meetsTarget ? 'Atinge o nível pedido.' : 'Ainda abaixo do nível pedido.'} />
        <StatCard label="Nível pedido" value={label(view.targetLevel)}
          caption="Definido quando a avaliação começou." />
        <StatCard label="Medidas cumpridas" value={formatPercent(view.coverage)}>
          <ProgressBar value={percent} max={100} label="Medidas cumpridas" />
        </StatCard>
      </div>

      <section aria-labelledby="domains-title" className="flex flex-col gap-3">
        <h2 id="domains-title" className="text-lg font-bold">Por área</h2>
        <Card className="overflow-x-auto p-0">
          <table className="w-full text-sm">
            <caption className="sr-only">Medidas cumpridas e por cumprir em cada área</caption>
            <thead>
              <tr className="border-b border-line-soft text-left text-ink-soft">
                <th scope="col" className="px-5 py-3 font-semibold">Área</th>
                <th scope="col" className="px-5 py-3 font-semibold">Situação</th>
                <th scope="col" className="px-5 py-3 text-right font-semibold">Medidas cumpridas</th>
              </tr>
            </thead>
            <tbody>
              {view.domains.map((d) => (
                <tr key={d.id} className="border-b border-line-soft last:border-b-0">
                  <th scope="row" className="px-5 py-3 text-left font-bold">{d.name}</th>
                  <td className="px-5 py-3">
                    {d.gaps.length > 0
                      ? <Badge tone="outline">{d.gaps.length} por cumprir</Badge>
                      : <Badge tone="signal">Tudo cumprido</Badge>}
                  </td>
                  <td className="px-5 py-3 text-right font-semibold">{d.compliant} de {d.total}</td>
                </tr>
              ))}
            </tbody>
          </table>
        </Card>
        <p className="text-sm text-ink-soft">Só aparecem as áreas com medidas avaliadas até ao nível pedido.</p>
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
                    {gap.reason && <p className="mt-1 text-sm text-ink-soft">{reasonText(gap.reason, gap.evidenceProviders)}</p>}
                  </div>
                  <Badge tone={gap.status === 'gap' ? 'dark' : 'signal'}>{STATUS_LABEL[gap.status]}</Badge>
                </Card>
              </li>
            ))}
          </ul>
        )}
      </section>

      <CurrentState changes={results.liveState?.controls ?? []} />
    </div>
  )
}

/** The team's message, when the current roadmap is the one of these results. The results never wait for it. */
function ValidatedNote({ assessmentId }: { assessmentId: string }) {
  const roadmap = useRoadmap()
  // A roadmap that failed to load shows nothing: the note is an extra, and the error is not worth hiding results for.
  if (roadmap.isError || roadmap.data?.assessmentId !== assessmentId) return null
  return <div className="mb-6"><TeamMessage note={roadmap.data.note} /></div>
}
