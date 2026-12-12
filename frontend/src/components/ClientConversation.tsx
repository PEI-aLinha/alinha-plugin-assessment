import { useEffect, useId, useRef, useState } from 'react'
import { ChevronDown, ChevronRight } from 'lucide-react'
import { ApiError, formatDateTime } from '@alinha/plugin-sdk'
import { Badge, Card, ChatComposer, ErrorState, MessageBubble, SkeletonRows, type BubbleVariant } from '@alinha/ui'
import {
  REPLY_MAX_LENGTH,
  useActiveHandoff,
  useConversationTyping,
  useHandoffConversation,
  useReplyToClient,
  useTypingPing,
  type HandoffMessage,
} from '../handoff'

const SPEAKER: Partial<Record<HandoffMessage['role'], { variant: BubbleVariant; label: string }>> = {
  user: { variant: 'user', label: 'Cliente' },
  consultant: { variant: 'consultant', label: 'Equipa' },
  assistant: { variant: 'assistant', label: 'Assistente' },
}

const HANDED_BACK = 'A conversa foi devolvida ao assistente.'

/** Friendly text for a failed reply: the host's own wording is technical. */
export function replyErrorMessage(error: unknown): string {
  if (error instanceof ApiError && error.status === 404) return 'Esta conversa já não está disponível.'
  if (error instanceof ApiError && error.status === 409) return `${HANDED_BACK} Já não pode responder.`
  return 'Não foi possível enviar a resposta. Tente de novo.'
}

/**
 * «Conversa com o cliente» on the consultant's review, collapsible: the client's conversation the assistant passed on,
 * with a box to answer. Open when one is waiting (unless the assessment is already validated), closed otherwise, and
 * the person can always toggle it. The consultant never starts a conversation here (decision of the plan). The messages
 * are the client's words and untrusted: shown as plain text.
 */
export function ClientConversation({ validated = false }: { validated?: boolean }) {
  const titleId = useId()
  const bodyId = useId()
  const active = useActiveHandoff()
  const [toggled, setToggled] = useState<boolean | null>(null)
  // A handoff seen while the review was open keeps its place when it is handed back, so the end is explained.
  const [seenId, setSeenId] = useState<string | null>(null)
  const waitingId = active.data?.conversationId ?? null
  useEffect(() => { if (waitingId) setSeenId(waitingId) }, [waitingId])
  const conversationId = waitingId ?? seenId
  const open = toggled ?? (!validated && conversationId !== null)
  const Chevron = open ? ChevronDown : ChevronRight

  return (
    <section aria-labelledby={titleId} className="flex flex-col gap-3">
      <h2 id={titleId} className="text-lg font-bold">
        <button type="button" aria-expanded={open} aria-controls={bodyId} onClick={() => setToggled(!open)}
          className="flex items-center gap-2 text-left focus-visible:outline-2 focus-visible:outline-signal">
          <Chevron className="size-4" aria-hidden />
          Conversa com o cliente
          {waitingId && <Badge tone="dark">À espera</Badge>}
        </button>
      </h2>
      <div id={bodyId} hidden={!open}>
        {open && <Body active={active} conversationId={conversationId} />}
      </div>
    </section>
  )
}

function Body({ active, conversationId }: { active: ReturnType<typeof useActiveHandoff>; conversationId: string | null }) {
  if (active.isError && !conversationId) return <ErrorState error={active.error} onRetry={() => void active.refetch()} />
  if (active.isPending) return <SkeletonRows rows={2} label="A carregar a conversa…" />
  if (!conversationId) {
    return (
      <Card>
        <p className="text-sm text-ink-soft">
          O cliente não pediu para falar com a equipa. Se pedir, a conversa aparece aqui e pode responder-lhe.
        </p>
      </Card>
    )
  }
  return <Conversation conversationId={conversationId} waiting={!!active.data} />
}

function Conversation({ conversationId, waiting }: { conversationId: string; waiting: boolean }) {
  const conversation = useHandoffConversation(conversationId)
  const handedOff = waiting && conversation.data?.status === 'handed_off'
  const typing = useConversationTyping(conversationId, handedOff)
  const listRef = useRef<HTMLOListElement>(null)
  const messages = conversation.data?.messages.filter((m) => m.role !== 'notice') ?? []
  const count = messages.length

  useEffect(() => {
    const list = listRef.current
    if (list) list.scrollTop = list.scrollHeight
  }, [count])

  if (conversation.isError) return <ErrorState error={conversation.error} onRetry={() => void conversation.refetch()} />
  if (conversation.isPending) return <SkeletonRows rows={3} label="A carregar as mensagens…" />
  const clientTyping = !!typing.data?.typing.includes('client')

  return (
    <Card className="flex flex-col gap-4">
      {count === 0 ? (
        <p className="text-sm text-ink-soft">Ainda não há mensagens.</p>
      ) : (
        <ol ref={listRef} aria-live="polite" aria-relevant="additions" aria-label="Mensagens da conversa"
          className="flex max-h-96 flex-col gap-3 overflow-y-auto">
          {messages.map((message) => <MessageItem key={message.id} message={message} />)}
        </ol>
      )}
      <p role="status" aria-live="polite" className="min-h-5 text-sm text-ink-soft">
        {clientTyping ? 'O cliente está a escrever…' : ''}
      </p>
      {!handedOff && <p role="status" className="text-sm font-semibold">{HANDED_BACK}</p>}
      <ReplyBox conversationId={conversationId} disabled={!handedOff} />
    </Card>
  )
}

function MessageItem({ message }: { message: HandoffMessage }) {
  const speaker = SPEAKER[message.role] ?? { variant: 'assistant' as const, label: 'Mensagem' }
  return (
    <li>
      <MessageBubble variant={speaker.variant} label={speaker.label} meta={formatDateTime(message.createdAt)}>
        {message.text}
      </MessageBubble>
    </li>
  )
}

function ReplyBox({ conversationId, disabled }: { conversationId: string; disabled: boolean }) {
  const [text, setText] = useState('')
  const reply = useReplyToClient(conversationId)
  const ping = useTypingPing(conversationId)
  const trimmed = text.trim()

  const send = () => {
    if (!trimmed) return
    reply.mutate(trimmed, { onSuccess: () => setText('') })
  }

  return (
    <div className="flex flex-col gap-2">
      <ChatComposer
        label="A sua resposta ao cliente"
        value={text}
        onChange={setText}
        onSubmit={send}
        onTyping={ping}
        maxLength={REPLY_MAX_LENGTH}
        placeholder="Escreva a sua resposta ao cliente…"
        busy={reply.isPending}
        disabled={disabled}
      />
      {reply.isError && <p role="alert" className="text-sm font-semibold text-danger">{replyErrorMessage(reply.error)}</p>}
    </div>
  )
}
