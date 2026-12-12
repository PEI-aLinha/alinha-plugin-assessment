import { useId } from 'react'
import { Bot } from 'lucide-react'
import { errorMessage, formatDateTime } from '@alinha/plugin-sdk'
import { Badge, Button, Card, ErrorState, SkeletonRows } from '@alinha/ui'
import {
  useAiSuggestions,
  useDecideAiSuggestion,
  useReplaceAiSuggestions,
  useRequestAiSuggestions,
  type AiSuggestionItem,
  type AiSuggestions,
} from '../aiSuggestions'

const AI_LABEL = 'Gerado por IA'
const DECISION_LABEL: Record<AiSuggestionItem['decision'], string> = {
  pending: 'Por decidir',
  accepted: 'Aceite',
  rejected: 'Rejeitada',
}

/**
 * The AI's suggested order for the roadmap, on the consultant's review screen (FR21, FR22). It is a draft: the
 * consultant accepts or rejects each suggestion, and the client only sees the accepted ones after validating the plan.
 * Everything the AI wrote (rationale, sources) is untrusted and rendered as text. The order comes from the server;
 * nothing is sorted here (RNF05). Once the assessment is validated the suggestions are closed: no buttons. While none
 * is accepted, the consultant can discard the proposal and ask the AI for a new one.
 */
export function AiSuggestionsPanel({ assessmentId, validated = false }: { assessmentId: string; validated?: boolean }) {
  const titleId = useId()
  const query = useAiSuggestions(assessmentId)
  const request = useRequestAiSuggestions(assessmentId)
  const decide = useDecideAiSuggestion(assessmentId)
  const replace = useReplaceAiSuggestions(assessmentId)

  const header = (
    <>
      <div className="flex flex-wrap items-center gap-2">
        <h2 id={titleId} className="text-lg font-bold">Sugestões da IA</h2>
        <Badge tone="outline" icon={<Bot className="size-3.5" aria-hidden />}>{AI_LABEL}</Badge>
      </div>
      <p className="text-sm text-ink-soft">
        A IA propõe uma ordem para as ações do plano em grupos de até 25, do nível mais básico para o mais exigente, e explica porquê. É só uma proposta: o cliente só vê as sugestões que aceitar,
        depois de validar o plano.
      </p>
    </>
  )

  if (query.isError) {
    return (
      <section aria-labelledby={titleId} className="flex flex-col gap-3">
        {header}
        <ErrorState error={query.error} onRetry={() => void query.refetch()} />
      </section>
    )
  }
  if (query.isPending) {
    return (
      <section aria-labelledby={titleId} className="flex flex-col gap-3">
        {header}
        <SkeletonRows rows={3} label="A carregar as sugestões da IA…" />
      </section>
    )
  }

  const suggestions: AiSuggestions = query.data
  const anyAccepted = suggestions.items.some((item) => item.decision === 'accepted')
  const asking = (
    <Button variant="secondary" size="sm" loading={request.isPending} onClick={() => request.mutate()}>
      {suggestions.status === 'none' ? 'Pedir sugestões à IA' : 'Tentar outra vez'}
    </Button>
  )

  return (
    <section aria-labelledby={titleId} className="flex flex-col gap-3">
      {header}

      {validated && (
        <p className="text-sm font-semibold">As sugestões ficaram fechadas quando o plano foi validado.</p>
      )}

      {(request.isPending || replace.isPending) && (
        <p className="text-sm" role="status">A pedir sugestões à IA… pode demorar até dois minutos.</p>
      )}
      {request.isError && <p role="alert" className="text-sm font-semibold">{errorMessage(request.error)}</p>}
      {replace.isError && <p role="alert" className="text-sm font-semibold">{errorMessage(replace.error)}</p>}

      {!validated && suggestions.status === 'none' && !request.isPending && asking}

      {!validated && suggestions.status === 'unavailable' && !request.isPending && (
        <div role="alert" className="flex flex-col items-start gap-2 text-sm">
          <p>
            A IA não está disponível agora. O plano mantém a ordem calculada pelas regras. Pode tentar outra vez mais tarde.
          </p>
          {asking}
        </div>
      )}

      {suggestions.status === 'ready' && !replace.isPending && (
        <>
          {decide.isError && <p role="alert" className="text-sm font-semibold">{errorMessage(decide.error)}</p>}
          <ul className="flex flex-col gap-2" aria-label="Sugestões da IA">
            {suggestions.items.map((item) => (
              <li key={item.id}>
                <Suggestion
                  item={item}
                  closed={validated}
                  busy={decide.isPending}
                  onDecide={(decision) => decide.mutate({ itemId: item.id, decision })}
                />
              </li>
            ))}
          </ul>
          {suggestions.model && suggestions.promptVersion && suggestions.generatedAt && (
            <p className="text-[0.75rem] text-muted">
              {`Modelo ${suggestions.model} · versão do pedido ${suggestions.promptVersion} · ${formatDateTime(suggestions.generatedAt)}`}
            </p>
          )}
          {!validated && (anyAccepted ? (
            <p className="text-sm text-ink-soft">Para pedir outra proposta à IA, rejeite primeiro as sugestões que aceitou.</p>
          ) : (
            <div className="flex flex-col items-start gap-2">
              <p className="text-sm text-ink-soft">
                Se esta proposta não servir, pode pedir outra à IA. Esta deixa de aparecer e as suas decisões sobre ela
                não contam.
              </p>
              <Button variant="secondary" size="sm" disabled={decide.isPending} onClick={() => replace.mutate()}>
                Pedir nova sugestão
              </Button>
            </div>
          ))}
        </>
      )}
    </section>
  )
}

function Suggestion({ item, closed, busy, onDecide }: {
  item: AiSuggestionItem
  closed: boolean
  busy: boolean
  onDecide: (decision: 'accepted' | 'rejected') => void
}) {
  const titleId = useId()
  return (
    <Card className="flex flex-col gap-2">
      <div className="flex flex-wrap items-center gap-2">
        <Badge tone="outline">{AI_LABEL}</Badge>
        <span className="text-[0.75rem] font-semibold text-ink-soft">
          {`Posição sugerida: ${item.suggestedRank} (pelas regras: ${item.position})`}
        </span>
        <Badge tone={item.decision === 'accepted' ? 'signal' : item.decision === 'rejected' ? 'dark' : 'neutral'}>
          {DECISION_LABEL[item.decision]}
        </Badge>
      </div>
      <p id={titleId} className="text-sm font-bold">{item.title}</p>
      {/* Untrusted AI text: rendered as a text node, never as HTML. */}
      <p className="text-sm">{item.rationale}</p>
      {item.sources.length > 0 && <p className="text-[0.75rem] text-ink-soft">{`Fontes: ${item.sources.join(', ')}`}</p>}
      {!closed && (
        <div className="flex gap-2">
          <Button size="sm" disabled={busy} aria-describedby={titleId} onClick={() => onDecide('accepted')}>Aceitar</Button>
          <Button variant="secondary" size="sm" disabled={busy} aria-describedby={titleId} onClick={() => onDecide('rejected')}>Rejeitar</Button>
        </div>
      )}
    </Card>
  )
}
