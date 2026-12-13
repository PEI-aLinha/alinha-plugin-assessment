import { Card } from '@alinha/ui'
import { useAssessmentTriage, useRoadmapTriage } from '../triageQueries'
import { FINDING_LABEL, TRIAGE_QUESTION, hasFindings, type Triage, type TriageFinding } from '../triage'
import { PageAi } from './PageAi'

const QUESTIONS = [{ label: 'Fazer a triagem', question: TRIAGE_QUESTION }] as const

/**
 * «Triagem com IA» at the top of the review: what the platform finds worth the consultant's attention, calculated by
 * fixed rules (RNF05), and, for who may use the assistant, a button that asks it to word them. It never says the
 * assessment is ready, and it proposes neither validating nor returning: the decision is the consultant's (RNF12).
 */
export function TriageCard({ assessmentId, framework }: { assessmentId: string; framework: string | undefined }) {
  const assessment = useAssessmentTriage(assessmentId)
  const roadmap = useRoadmapTriage(framework)

  return (
    <Card role="region" aria-labelledby="triage-title" className="flex flex-col gap-4">
      <div className="flex flex-col gap-1">
        <h2 id="triage-title" className="text-lg font-bold">Triagem com IA</h2>
        <p className="text-sm text-ink-soft">
          A decisão é sua. A plataforma assinala o que olhar primeiro, com regras fixas; a IA só o explica e pode propor um rascunho da mensagem.
        </p>
      </div>
      <PageAi questions={QUESTIONS} className="" />
      {assessment.isPending && <p className="text-sm text-ink-soft">A calcular a triagem…</p>}
      {assessment.isError && <p className="text-sm text-ink-soft">Não foi possível calcular a triagem das respostas.</p>}
      {assessment.data && <TriageSection title="Respostas" unit="perguntas" triage={assessment.data.triage} />}
      {roadmap.data && <TriageSection title="Plano de ação" unit="ações" triage={roadmap.data.triage} />}
    </Card>
  )
}

function TriageSection({ title, unit, triage }: { title: string; unit: string; triage: Triage }) {
  const { counts } = triage
  return (
    <div className="flex flex-col gap-2">
      <h3 className="text-sm font-bold">{title}</h3>
      <ul aria-label={`Resumo — ${title}`} className="flex flex-wrap gap-2 text-sm">
        <li className="rounded-full bg-paper-soft px-3 py-1"><strong>{counts.blocking}</strong> a resolver</li>
        <li className="rounded-full bg-paper-soft px-3 py-1"><strong>{counts.attention}</strong> a rever</li>
        <li className="rounded-full bg-paper-soft px-3 py-1"><strong>{counts.ok}</strong> sem observações</li>
      </ul>
      {!hasFindings(triage) && <p className="text-sm text-ink-soft">Nenhuma das {unit} tem observações.</p>}
      <Findings heading="A resolver" findings={triage.blocking} />
      <Findings heading="A rever" findings={triage.attention} />
    </div>
  )
}

function Findings({ heading, findings }: { heading: string; findings: readonly TriageFinding[] }) {
  if (findings.length === 0) return null
  return (
    <div className="flex flex-col gap-1">
      <p className="text-xs font-bold uppercase tracking-wide text-ink-soft">{heading}</p>
      <ul className="flex flex-col gap-1 text-sm">
        {findings.map((finding) => (
          <li key={`${finding.code}-${finding.subjectId}`}>
            <span className="font-semibold">{FINDING_LABEL[finding.code]}</span>
            {': '}
            {finding.title}
          </li>
        ))}
      </ul>
    </div>
  )
}
