import { AlertTriangle, ShieldCheck } from 'lucide-react'
import { formatDate } from '@alinha/plugin-sdk'
import { Badge } from '@alinha/ui'
import type { AnswerValue, QuestionVerification } from '../api'

/** The providers the client may connect, by plugin id; any other is "uma verificação automática". */
const PROVIDER_LABEL: Record<string, string> = {
  'code-repository': 'repositório de código',
  'external-surface': 'análise do site e domínio',
}

const providerName = (id: string) => PROVIDER_LABEL[id] ?? 'verificação automática'

const TECHNICAL = new Set(['technically-verified', 'continuously-verified'])

/**
 * The results that give the status, as the server decides it: the failed ones for "not-satisfied", the technical ones
 * that passed for "verified". The note names only these, so one provider's failure does not accuse the others.
 */
const reasonsFor = (verification: QuestionVerification) => {
  const reasons = verification.status === 'verified'
    ? verification.evidence.filter((e) => e.outcome === 'satisfied' && TECHNICAL.has(e.strength))
    : verification.evidence.filter((e) => e.outcome === 'not-satisfied')
  return reasons.length > 0 ? reasons : verification.evidence
}

/**
 * A conflict: a provider says it is not so, and the answer is "Sim". Worked out from the answer the page has, as the
 * server does, so it follows an answer saved a moment ago without reloading the assessment.
 */
const conflictOf = (verification: QuestionVerification, answer: AnswerValue | null) =>
  verification.status === 'not-satisfied' && answer === 'yes'

/**
 * What the evidence providers say about the question (assessment#10), under the answer. Verified: what the provider
 * checked agrees. Not satisfied: a check failed, said plainly; when the answer is "Sim" it is a conflict, which the
 * consultant reviews. It never changes the answer: the person still answers.
 */
export function VerificationNote({ verification, answer }: { verification: QuestionVerification | null | undefined; answer: AnswerValue | null }) {
  if (!verification) return null
  const reasons = reasonsFor(verification)
  const sources = [...new Set(reasons.map((e) => providerName(e.provider)))].join(', ')
  // Compared as dates: as text, `…00.5Z` sorts before `…00Z` although it is later.
  const latest = reasons.map((e) => e.collectedAt).sort((a, b) => Date.parse(a) - Date.parse(b)).at(-1)
  const when = latest ? ` a ${formatDate(latest)}` : ''

  if (verification.status === 'verified') {
    return (
      <p className="flex items-start gap-2 rounded-[10px] bg-signal-soft px-3.5 py-2.5 text-sm font-semibold text-brand">
        <ShieldCheck className="mt-[2px] size-4 shrink-0" aria-hidden />
        <span>Verificado tecnicamente ({sources}{when}).</span>
      </p>
    )
  }
  return (
    <p className="flex items-start gap-2 rounded-[10px] border border-danger/40 bg-paper px-3.5 py-2.5 text-sm font-semibold text-danger">
      <AlertTriangle className="mt-[2px] size-4 shrink-0" aria-hidden />
      <span>
        {conflictOf(verification, answer)
          ? `A resposta é «Sim», mas a verificação automática (${sources}${when}) encontrou um problema. A equipa de consultoria vai rever esta pergunta.`
          : `A verificação automática (${sources}${when}) encontrou um problema nesta prática.`}
      </span>
    </p>
  )
}

/** The short form for a list row: only when there is something to say. */
export function VerificationBadge({ verification, answer }: { verification: QuestionVerification | null | undefined; answer: AnswerValue | null }) {
  if (!verification) return null
  if (verification.status === 'verified') return <Badge tone="neutral" icon={<ShieldCheck className="size-3.5" aria-hidden />}>Verificada</Badge>
  return conflictOf(verification, answer)
    ? <Badge tone="dark" icon={<AlertTriangle className="size-3.5" aria-hidden />}>Em conflito</Badge>
    : null
}
