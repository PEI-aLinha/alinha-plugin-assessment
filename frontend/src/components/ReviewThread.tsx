import { useState } from 'react'
import { MessageSquare } from 'lucide-react'
import { errorMessage, formatDate, useUserNames } from '@alinha/plugin-sdk'
import { Badge, Button, Card, ErrorState, Field, Select, SkeletonRows, TextArea, useToast } from '@alinha/ui'
import { MAX_COMMENT, SIDE_LABEL, type ReviewComment } from '../review'
import { useAddComment, useReviewThread } from '../reviewQueries'

/** The whole assessment, as the first choice of "about what". */
const WHOLE = 'whole'

export interface CommentTarget {
  id: string
  title: string
}

/**
 * The conversation between the consultancy and the client about one assessment (item 15): why it was returned and
 * short comments on a control, in the order written. Both sides read it and write in it; the side comes from the
 * server, never from here. Free text from people: shown as text only.
 */
export function ReviewThread({ assessmentId, controls }: { assessmentId: string; controls: readonly CommentTarget[] }) {
  const thread = useReviewThread(assessmentId)
  const titles = new Map(controls.map((c) => [c.id, c.title]))
  const { nameOf } = useUserNames((thread.data ?? []).map((c) => c.authorId))

  return (
    <section aria-labelledby="thread-title" className="flex flex-col gap-3">
      <h2 id="thread-title" className="text-lg font-bold">Conversa com a equipa de consultoria</h2>
      {thread.isError && <ErrorState error={thread.error} onRetry={() => void thread.refetch()} />}
      {thread.isPending && <SkeletonRows rows={2} label="A carregar os comentários…" />}
      {thread.data && thread.data.length === 0 && <p className="text-sm text-ink-soft">Ainda não há comentários.</p>}
      {thread.data && thread.data.length > 0 && (
        <ol className="flex flex-col gap-2" aria-label="Comentários">
          {thread.data.map((comment) => (
            <CommentItem key={comment.id} comment={comment} author={nameOf(comment.authorId)}
              about={comment.controlId ? (titles.get(comment.controlId) ?? comment.controlId) : undefined} />
          ))}
        </ol>
      )}
      <CommentForm assessmentId={assessmentId} controls={controls} />
    </section>
  )
}

function CommentItem({ comment, author, about }: { comment: ReviewComment; author: string; about?: string }) {
  return (
    <li>
      <Card className="flex flex-col gap-1.5">
        <div className="flex flex-wrap items-center gap-2 text-sm">
          <strong>{author}</strong>
          <Badge tone={comment.side === 'consultant' ? 'dark' : 'outline'}>{SIDE_LABEL[comment.side]}</Badge>
          {comment.kind === 'returned' && <Badge tone="signal">Avaliação devolvida</Badge>}
          <span className="text-ink-soft">{formatDate(comment.createdAt)}</span>
        </div>
        {about && <p className="text-[0.8125rem] text-ink-soft">Sobre: {about}</p>}
        <p className="whitespace-pre-line text-sm">{comment.body}</p>
      </Card>
    </li>
  )
}

function CommentForm({ assessmentId, controls }: { assessmentId: string; controls: readonly CommentTarget[] }) {
  const toast = useToast()
  const add = useAddComment(assessmentId)
  const [body, setBody] = useState('')
  const [about, setAbout] = useState(WHOLE)

  const send = () => {
    add.mutateAsync({ body: body.trim(), controlId: about === WHOLE ? null : about })
      .then(() => {
        setBody('')
        toast.show('Comentário enviado.', 'success')
      })
      .catch((e: unknown) => toast.show(errorMessage(e), 'error'))
  }

  return (
    <Card className="flex flex-col gap-3">
      <Field label="Sobre">
        {(props) => (
          <Select id={props.id} describedBy={props.describedBy} value={about} onChange={setAbout}
            options={[{ value: WHOLE, label: 'A avaliação toda' }, ...controls.map((c) => ({ value: c.id, label: c.title }))]} />
        )}
      </Field>
      <Field label="Comentário" hint={`Até ${MAX_COMMENT} caracteres.`}>
        {(props) => (
          <TextArea id={props.id} aria-describedby={props.describedBy} value={body} maxLength={MAX_COMMENT}
            onChange={(e) => setBody(e.target.value)} />
        )}
      </Field>
      <div>
        <Button icon={<MessageSquare className="size-4" aria-hidden />} loading={add.isPending} disabled={body.trim() === ''} onClick={send}>
          Enviar comentário
        </Button>
      </div>
    </Card>
  )
}
