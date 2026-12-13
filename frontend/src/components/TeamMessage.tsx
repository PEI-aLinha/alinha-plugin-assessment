import { MessageSquareText } from 'lucide-react'
import { Card } from '@alinha/ui'

/**
 * «Mensagem da equipa»: the note the consultant left when validating the plan. It is untrusted text, so it is rendered
 * as plain text only (React escapes it; no markdown, no links), keeping the line breaks.
 */
export function TeamMessage({ note }: { note: string | null | undefined }) {
  if (!note) return null
  return (
    <Card className="flex max-w-[960px] flex-col gap-2">
      <h2 className="flex items-center gap-2 text-lg font-bold">
        <MessageSquareText className="size-4" aria-hidden />
        Mensagem da equipa
      </h2>
      <p className="whitespace-pre-wrap break-words text-sm">{note}</p>
    </Card>
  )
}
