import { Lightbulb } from 'lucide-react'
import { formatDate } from '@alinha/plugin-sdk'
import { Button } from '@alinha/ui'
import type { AnswerSuggestion } from '../api'
import { ANSWER_LABEL } from '../questionnaire'
import { providerSource } from '../reasons'

/**
 * "Sugerido pela verificação do site em 11/12": an answer drawn from a provider's results. The person confirms it,
 * which saves it as their answer, or ignores it; nothing is ever answered for them.
 */
export function AnswerSuggestionChip({ suggestion, onConfirm, onIgnore }: {
  suggestion: AnswerSuggestion
  onConfirm: () => void
  onIgnore: () => void
}) {
  return (
    <div role="note" className="flex flex-wrap items-center gap-3 rounded-[10px] bg-paper-soft px-3.5 py-2.5 text-sm">
      <Lightbulb className="size-4 shrink-0 text-brand" aria-hidden />
      <span className="min-w-0 flex-1">
        Sugerido pela {providerSource(suggestion.provider)} em {formatDate(suggestion.basedOn)}:{' '}
        <strong>{ANSWER_LABEL[suggestion.answer]}</strong>
        {suggestion.basis === 'failed' ? ' (encontrou um problema).' : ' (só vê uma parte da empresa).'} Confirme se é assim.
      </span>
      <Button variant="secondary" onClick={onConfirm}>Usar esta resposta</Button>
      <Button variant="secondary" onClick={onIgnore}>Ignorar</Button>
    </div>
  )
}
