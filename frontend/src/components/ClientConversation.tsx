import { useId, useState, type FormEvent } from 'react'
import { MessageCircle } from 'lucide-react'
import { errorMessage, formatDateTime } from '@alinha/plugin-sdk'
import { Button, Card, ErrorState, SkeletonRows, TextArea } from '@alinha/ui'
import {
  REPLY_MAX_LENGTH,
  useActiveHandoff,
  useHandoffConversation,
  useReplyToClient,
  type HandoffMessage,
} from '../handoff'

const SPEAKER: Partial<Record<HandoffMessage['role'], string>> = {
  user: 'Cliente',
  consultant: 'Equipa',
  assistant: 'Assistente',
}

/**
 * «Conversa com o cliente» on the consultant's review: the client's conversation the assistant passed on, with a box
 * to answer. The consultant never starts a conversation here (decision of the plan): without one, the section only says
 * so. The messages are the client's words and untrusted: shown as plain text.
 */
export function ClientConversation() {
  const titleId = useId()
  const active = useActiveHandoff()
  const heading = <h2 id={titleId} className="text-lg font-bold">Conversa com o cliente</h2>

  if (active.isError) {
    return <section aria-labelledby={titleId} className="flex flex-col gap-3">{heading}<ErrorState error={active.error} onRetry={() => void active.refetch()} /></section>
  }
  if (active.isPending) {
    return <section aria-labelledby={titleId} className="flex flex-col gap-3">{heading}<SkeletonRows rows={2} label="A carregar a conversa…" /></section>
  }
  if (!active.data) {
    return (
      <section aria-labelledby={titleId} className="flex flex-col gap-3">
        {heading}
        <Card>
          <p className="text-sm text-ink-soft">
            O cliente não pediu para falar com a equipa. Se pedir, a conversa aparece aqui e pode responder-lhe.
          </p>
        </Card>
      </section>
    )
  }
  return (
    <section aria-labelledby={titleId} className="flex flex-col gap-3">
      {heading}
      <Conversation conversationId={active.data.conversationId} />
    </section>
  )
}

function Conversation({ conversationId }: { conversationId: string }) {
  const conversation = useHandoffConversation(conversationId)
  if (conversation.isError) return <ErrorState error={conversation.error} onRetry={() => void conversation.refetch()} />
  if (conversation.isPending) return <SkeletonRows rows={3} label="A carregar as mensagens…" />
  const messages = conversation.data.messages.filter((m) => m.role !== 'notice')
  return (
    <Card className="flex flex-col gap-4">
      {messages.length === 0 ? (
        <p className="text-sm text-ink-soft">Ainda não há mensagens.</p>
      ) : (
        <ol className="flex max-h-96 flex-col gap-3 overflow-y-auto" aria-label="Mensagens da conversa">
          {messages.map((message) => <MessageItem key={message.id} message={message} />)}
        </ol>
      )}
      <ReplyBox conversationId={conversationId} />
    </Card>
  )
}

function MessageItem({ message }: { message: HandoffMessage }) {
  const fromTeam = message.role === 'consultant'
  return (
    <li className={fromTeam ? 'ml-8 rounded-lg bg-brand/10 p-3' : 'mr-8 rounded-lg bg-paper-soft p-3'}>
      <p className="text-xs font-bold text-ink-soft">
        {SPEAKER[message.role] ?? 'Mensagem'} · {formatDateTime(message.createdAt)}
      </p>
      <p className="whitespace-pre-wrap text-sm">{message.text}</p>
    </li>
  )
}

function ReplyBox({ conversationId }: { conversationId: string }) {
  const [text, setText] = useState('')
  const reply = useReplyToClient(conversationId)
  const trimmed = text.trim()

  const send = (event: FormEvent) => {
    event.preventDefault()
    if (!trimmed) return
    reply.mutate(trimmed, { onSuccess: () => setText('') })
  }

  return (
    <form onSubmit={send} className="flex flex-col gap-2">
      <label htmlFor="client-reply" className="text-sm font-bold">A sua resposta ao cliente</label>
      <TextArea id="client-reply" value={text} maxLength={REPLY_MAX_LENGTH} onChange={(e) => setText(e.target.value)} />
      <div className="flex flex-wrap items-center gap-3">
        <Button type="submit" icon={<MessageCircle className="size-4" aria-hidden />} loading={reply.isPending} disabled={!trimmed}>
          Enviar ao cliente
        </Button>
        {reply.isError && <p role="alert" className="text-sm">{errorMessage(reply.error)}</p>}
      </div>
    </form>
  )
}
