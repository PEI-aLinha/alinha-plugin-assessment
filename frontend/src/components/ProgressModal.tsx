import { useState } from 'react'
import { errorMessage, fieldErrors } from '@alinha/plugin-sdk'
import { Button, DateInput, Field, Modal, Segmented, Select, useToast } from '@alinha/ui'
import { useMembers } from '../assessmentQueries'
import { STATUS_OPTIONS, type ActionStatus, type RoadmapAction } from '../roadmap'
import { useActionProgress } from '../roadmapQueries'

/** The Select has no empty value of its own, so "nobody" needs one. */
const NOBODY = 'nobody'

/** The organization says where an action is, who does it and until when. */
export function ProgressModal({ action, onClose }: { action: RoadmapAction; onClose: () => void }) {
  const toast = useToast()
  const members = useMembers(true)
  const save = useActionProgress(action.id)
  const [status, setStatus] = useState<ActionStatus>(action.status ?? 'todo')
  const [assignee, setAssignee] = useState(action.assigneeId ?? NOBODY)
  const [dueDate, setDueDate] = useState(action.dueOn ?? '')
  const [error, setError] = useState<string | undefined>()
  const people = (members.data ?? []).map((m) => ({ value: m.id, label: m.name ?? m.email ?? 'Pessoa sem nome' }))

  const close = () => { if (!save.isPending) onClose() }
  const submit = () => {
    save.mutateAsync({ status, assigneeId: assignee === NOBODY ? null : assignee, dueDate: dueDate || null })
      .then(() => {
        toast.show('Ação atualizada.', 'success')
        onClose()
      })
      .catch((e: unknown) => {
        const field = fieldErrors(e).assigneeId
        if (field) setError(field)
        else toast.show(errorMessage(e), 'error')
      })
  }

  return (
    <Modal open onOpenChange={(open) => { if (!open) close() }} title="Atualizar a ação" description={action.title}
      footer={<>
        <Button variant="secondary" disabled={save.isPending} onClick={close}>Cancelar</Button>
        <Button loading={save.isPending} onClick={submit}>Guardar</Button>
      </>}>
      <div className="flex flex-col gap-1.5">
        <span id="action-status" className="text-[0.875rem] font-semibold text-ink">Estado</span>
        <Segmented labelledBy="action-status" value={status} onChange={setStatus} options={STATUS_OPTIONS} />
      </div>
      {members.isError && <p role="alert" className="text-sm font-semibold text-danger">{errorMessage(members.error)}</p>}
      <Field label="Quem faz" error={error}>
        {(props) => (
          <Select id={props.id} describedBy={props.describedBy} invalid={props.invalid} value={assignee}
            onChange={(v) => { setAssignee(v); setError(undefined) }}
            options={[{ value: NOBODY, label: 'Ninguém' }, ...people]} />
        )}
      </Field>
      <Field label="Até quando" optional>
        {(props) => <DateInput id={props.id} describedBy={props.describedBy} value={dueDate} onChange={setDueDate} />}
      </Field>
    </Modal>
  )
}
