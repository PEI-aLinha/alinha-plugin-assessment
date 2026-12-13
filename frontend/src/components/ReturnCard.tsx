import { useState } from 'react'
import { Undo2 } from 'lucide-react'
import { errorMessage } from '@alinha/plugin-sdk'
import { Button, Card, Field, Modal, TextArea, useToast } from '@alinha/ui'
import { MAX_COMMENT } from '../review'
import { useReturnAssessment } from '../reviewQueries'

/**
 * "Devolver ao cliente": the consultant sends an evaluated assessment back with a short reason. The answers open again
 * and the client is told; the results and plan computed so far are dropped and come back after the next submission.
 */
export function ReturnCard({ assessmentId }: { assessmentId: string }) {
  const toast = useToast()
  const giveBack = useReturnAssessment(assessmentId)
  const [open, setOpen] = useState(false)
  const [comment, setComment] = useState('')

  const close = (next: boolean) => {
    if (giveBack.isPending) return
    setOpen(next)
    if (!next) giveBack.reset()
  }
  const confirm = () => {
    giveBack.mutateAsync({ comment: comment.trim() })
      .then(() => {
        toast.show('Avaliação devolvida ao cliente.', 'success')
        setOpen(false)
        setComment('')
      })
      .catch((e: unknown) => toast.show(errorMessage(e), 'error'))
  }

  return (
    <Card className="flex flex-wrap items-center justify-between gap-3">
      <p className="min-w-0 flex-1 text-sm">
        Falta alguma coisa nas respostas? Devolva a avaliação ao cliente com um comentário. Ele pode corrigir e voltar a submeter.
      </p>
      <Button variant="secondary" icon={<Undo2 className="size-4" aria-hidden />} onClick={() => setOpen(true)}>
        Devolver ao cliente
      </Button>
      <Modal open={open} onOpenChange={close} title="Devolver ao cliente?"
        description="As respostas voltam a poder ser alteradas. Os resultados e o plano calculados até agora são descartados e voltam a ser calculados quando o cliente submeter de novo."
        footer={<>
          <Button variant="secondary" disabled={giveBack.isPending} onClick={() => close(false)}>Cancelar</Button>
          <Button loading={giveBack.isPending} disabled={comment.trim() === ''} onClick={confirm}>Devolver</Button>
        </>}>
        <Field label="O que o cliente deve rever" hint={`Até ${MAX_COMMENT} caracteres.`}>
          {(props) => (
            <TextArea id={props.id} aria-describedby={props.describedBy} value={comment} maxLength={MAX_COMMENT}
              onChange={(e) => setComment(e.target.value)} />
          )}
        </Field>
      </Modal>
    </Card>
  )
}
