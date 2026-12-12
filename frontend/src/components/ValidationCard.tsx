import { useState } from 'react'
import { CheckCircle2 } from 'lucide-react'
import { errorMessage } from '@alinha/plugin-sdk'
import { Button, Card, Field, Modal, TextArea, useToast } from '@alinha/ui'
import { NOTE_MAX_LENGTH, type Roadmap } from '../roadmap'
import { useValidateRoadmap } from '../roadmapQueries'

/**
 * The consultant's last step and the only place to validate (RNF12: never the AI). Validation is what releases results
 * to the client, so it is offered even with no actions (all controls met) and asks for a confirmation first.
 */
export function ValidationCard({ roadmap }: { roadmap: Roadmap }) {
  const [confirming, setConfirming] = useState(false)
  const validate = useValidateRoadmap(roadmap.assessmentId)
  const toast = useToast()
  const [note, setNote] = useState('')
  const trimmed = note.trim()
  const confirm = () =>
    validate.mutate(trimmed ? { note: trimmed } : undefined, {
      onSuccess: () => {
        setConfirming(false)
        toast.show('Avaliação validada. O cliente já vê os resultados e o plano.', 'success')
      },
    })

  return (
    <Card className="flex flex-col gap-3">
      <h2 className="text-lg font-bold">Validar avaliação e plano</h2>
      <p className="text-sm text-ink-soft">
        {roadmap.actions.length === 0
          ? 'Não há medidas em falta. Confirme as respostas e valide: só então o cliente vê os resultados.'
          : 'Depois de rever os resultados, as respostas, o plano e as sugestões da IA, valide: só então o cliente vê os resultados e o plano.'}
      </p>
      <Field label="Mensagem para o cliente" optional
        hint={<>O cliente lê-a junto com o plano, como texto simples. <span aria-label={`${note.length} de ${NOTE_MAX_LENGTH} carateres`}>{note.length}/{NOTE_MAX_LENGTH}</span></>}>
        {({ id, describedBy }) => (
          <TextArea id={id} aria-describedby={describedBy} value={note} maxLength={NOTE_MAX_LENGTH} onChange={(e) => setNote(e.target.value)} />
        )}
      </Field>
      <div>
        <Button icon={<CheckCircle2 className="size-4" aria-hidden />} onClick={() => setConfirming(true)}>
          Validar avaliação e plano
        </Button>
      </div>
      <Modal
        open={confirming}
        onOpenChange={setConfirming}
        title="Validar a avaliação e o plano?"
        description="O cliente passa a ver os resultados e o plano de ação, e as sugestões da IA que aceitou. Não é possível desfazer."
        footer={
          <>
            <Button variant="secondary" onClick={() => setConfirming(false)}>Cancelar</Button>
            <Button loading={validate.isPending} onClick={confirm}>Sim, validar</Button>
          </>
        }
      >
        {validate.isError && <p role="alert" className="text-sm">{errorMessage(validate.error)}</p>}
      </Modal>
    </Card>
  )
}
