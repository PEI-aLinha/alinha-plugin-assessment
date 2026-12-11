import { useRef, useState } from 'react'
import { errorMessage } from '@alinha/plugin-sdk'
import { Button, Modal, useToast } from '@alinha/ui'
import { useBulkDelegate } from '../assessmentQueries'
import { analystLabel, DelegationFields, useAnalysts } from './DelegationFields'

const questions = (n: number) => (n === 1 ? '1 pergunta' : `${n} perguntas`)

/**
 * Delegates the selected questions to one analyst at once (assessment#4, US14): the bar above the list and its dialog.
 */
export function BulkDelegation({ assessmentId, selected, delegated, selectable, onSelect }: {
  assessmentId: string
  /** The picked questions, in the section's order. */
  selected: string[]
  /** The questions already with an analyst. */
  delegated: ReadonlySet<string>
  /** Every question that can be picked. */
  selectable: string[]
  onSelect: (questionIds: string[]) => void
}) {
  const toast = useToast()
  const [open, setOpen] = useState(false)
  const [assignee, setAssignee] = useState('')
  const [dueDate, setDueDate] = useState('')
  const [fieldError, setFieldError] = useState<string | undefined>()
  const [failure, setFailure] = useState<string | undefined>()
  const team = useAnalysts(open)
  const { send, progress } = useBulkDelegate(assessmentId)
  // After sending, the focus goes to the first delegated row: the selection it was opened for is gone.
  const focusTarget = useRef<string | null>(null)
  const taken = selected.filter((id) => delegated.has(id)).length

  const start = () => {
    focusTarget.current = null
    setAssignee('')
    setDueDate('')
    setFieldError(undefined)
    setFailure(undefined)
    setOpen(true)
  }
  const close = () => { if (!send.isPending) setOpen(false) }
  const submit = async () => {
    if (!assignee) { setFieldError('Escolha um analista.'); return }
    setFailure(undefined)
    const total = selected.length
    const { done, error } = await send.mutateAsync({ questionIds: selected, assigneeId: assignee, dueDate: dueDate || null })
    onSelect(selected.filter((id) => !done.includes(id)))
    if (error) {
      setFailure(`${done.length} de ${questions(total)} delegadas. ${errorMessage(error)}`)
      return
    }
    focusTarget.current = done[0] ?? null
    const who = team.analysts.find((m) => m.id === assignee)
    toast.show(`${questions(total)} ${total === 1 ? 'delegada' : 'delegadas'}${who ? ` a ${analystLabel(who)}` : ''}.`, 'success')
    setOpen(false)
  }

  return (
    <>
      {selectable.length > 0 && (
        <div className="flex flex-wrap items-center gap-3">
          <p role="status" className="min-w-0 flex-1 text-sm font-semibold text-ink-soft">
            {selected.length === 0 ? 'Nenhuma pergunta selecionada' : `${questions(selected.length)} ${selected.length === 1 ? 'selecionada' : 'selecionadas'}`}
          </p>
          <Button variant="ghost" size="sm" onClick={() => onSelect(selected.length === selectable.length ? [] : selectable)}>
            {selected.length === selectable.length ? 'Limpar seleção' : 'Selecionar todas'}
          </Button>
          <Button size="sm" disabled={selected.length === 0} onClick={start}>Delegar selecionadas</Button>
        </div>
      )}
      <Modal open={open} onOpenChange={(o) => { if (!o) close() }} title={selected.length > 0 ? `Delegar ${questions(selected.length)}` : 'Delegar perguntas'}
        description="A pessoa escolhida recebe-as nas suas tarefas e só vê estas perguntas, não o resto da avaliação."
        focusOnClose={() => (focusTarget.current ? document.querySelector<HTMLElement>(`[data-question="${focusTarget.current}"]`) : null)}
        footer={team.analysts.length > 0 && selected.length > 0 && <>
          <Button variant="secondary" disabled={send.isPending} onClick={close}>Cancelar</Button>
          <Button loading={send.isPending} onClick={() => void submit()}>Delegar</Button>
        </>}>
        {taken > 0 && (
          <p className="text-sm text-ink-soft">
            {taken === 1 ? '1 pergunta já está delegada' : `${taken} perguntas já estão delegadas`}: passa para quem
            escolher agora e, sem data, deixa de ter prazo.
          </p>
        )}
        <DelegationFields team={team} assignee={assignee} dueDate={dueDate} onDueDate={setDueDate} error={fieldError}
          onAssignee={(v) => { setAssignee(v); setFieldError(undefined) }} />
        {send.isPending && <p role="status" className="text-sm text-ink-soft">A delegar {progress} de {selected.length}…</p>}
        {failure && <p role="alert" className="text-sm font-semibold text-danger">{failure}</p>}
      </Modal>
    </>
  )
}
