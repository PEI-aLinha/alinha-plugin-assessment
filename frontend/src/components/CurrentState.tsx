import { formatDate } from '@alinha/plugin-sdk'
import { Badge, Card } from '@alinha/ui'
import { reasonText } from '../reasons'
import { STATUS_LABEL, type AssessmentResults } from '../results'

type Change = NonNullable<AssessmentResults['liveState']>['controls'][number]

/**
 * What today differs from the stored result, because of the automatic checks run since: the result above is the one
 * that was reviewed and stays as it is. Nothing is shown when nothing differs.
 */
export function CurrentState({ changes }: { changes: readonly Change[] }) {
  if (changes.length === 0) return null
  return (
    <section aria-labelledby="current-title" className="flex flex-col gap-3">
      <h2 id="current-title" className="text-lg font-bold">Estado atual</h2>
      <p className="text-sm text-ink-soft">
        Desde a avaliação, as verificações automáticas mudaram a situação destas medidas. Os resultados acima continuam
        a ser os que foram revistos.
      </p>
      <ul className="flex flex-col gap-2" aria-label="Alterações desde a avaliação">
        {changes.map((change) => (
          <li key={change.controlId}>
            <Card className="flex flex-wrap items-center gap-3">
              <div className="min-w-0 flex-1">
                <p className="text-sm font-bold">{change.title}</p>
                <p className="mt-1 text-sm text-ink-soft">
                  {change.reason ? reasonText(change.reason, change.evidenceProviders) : 'A verificação automática já não encontra problemas.'}
                  {' '}Alterado a {formatDate(change.changedAt)}.
                </p>
              </div>
              <Badge tone={change.status === 'gap' ? 'dark' : 'signal'}>{STATUS_LABEL[change.status]}</Badge>
            </Card>
          </li>
        ))}
      </ul>
    </section>
  )
}
