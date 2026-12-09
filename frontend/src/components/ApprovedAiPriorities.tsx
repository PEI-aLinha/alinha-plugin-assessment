import { useId } from 'react'
import { Bot } from 'lucide-react'
import { Badge, Card } from '@alinha/ui'
import { useAiSuggestions } from '../aiSuggestions'

/**
 * The AI suggestions the consultant accepted, on the client's results (FR22). The client's API answers only after
 * validation and only with accepted items, in their suggested order (`suggestedRank`, from the server: nothing is
 * sorted here). They say where to start; the actions and their status stay the Compliance Engine's (RNF05). Labelled
 * AI-generated (AI Act), with the AI's rationale and sources rendered as text. Renders nothing when there is none,
 * and nothing when it cannot be read: the results never depend on it.
 */
export function ApprovedAiPriorities({ assessmentId }: { assessmentId: string }) {
  const titleId = useId()
  const query = useAiSuggestions(assessmentId)
  // The client's API sends only accepted items, but a reviewer gets every item from the same endpoint: never label a
  // pending or rejected one as approved.
  const accepted = query.data?.status === 'ready' ? query.data.items.filter((item) => item.decision === 'accepted') : []
  if (accepted.length === 0) return null

  return (
    <section aria-labelledby={titleId} className="flex flex-col gap-3">
      <div className="flex flex-wrap items-center gap-2">
        <h2 id={titleId} className="text-lg font-bold">Por onde começar</h2>
        <Badge tone="outline" icon={<Bot className="size-3.5" aria-hidden />}>Gerado por IA · aprovado pelo consultor</Badge>
      </div>
      <p className="text-sm text-ink-soft">
        A IA sugeriu uma ordem para algumas ações e o seu consultor aprovou-a. As medidas e o que falta cumprir continuam a
        ser calculados pelas regras da plataforma.
      </p>
      <ol className="flex flex-col gap-2" aria-label="Ações por onde começar">
        {accepted.map((item, index) => (
          <li key={item.id}>
            <Card className="flex flex-col gap-1">
              <p className="text-sm font-bold">{`${index + 1}. ${item.title}`}</p>
              {/* Untrusted AI text: rendered as a text node, never as HTML. */}
              <p className="text-sm">{item.rationale}</p>
              {item.sources.length > 0 && (
                <p className="text-[0.75rem] text-ink-soft">{`Fontes: ${item.sources.join(', ')}`}</p>
              )}
            </Card>
          </li>
        ))}
      </ol>
    </section>
  )
}
