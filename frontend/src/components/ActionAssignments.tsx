import { useState } from 'react'
import { Bell, UserPlus } from 'lucide-react'
import { ApiError, errorMessage, useUserNames } from '@alinha/plugin-sdk'
import { Button, Card, DateInput, Select, useToast } from '@alinha/ui'
import { inOrder, type RoadmapAction } from '../roadmap'
import { REMINDER_TOO_SOON } from '../review'
import { useAssignAction, useAssignees, useRemindAction } from '../reviewQueries'

/**
 * The consultant gives each action of the validated plan to a person of the client and reminds them (item 15). It uses
 * the organization's tasks: the person finds the action in their task list and the reminder shows in their bell.
 */
export function ActionAssignments({ actions }: { actions: readonly RoadmapAction[] }) {
  const assignees = useAssignees(true)
  const { nameOf } = useUserNames((assignees.data ?? []).map((a) => a.id))
  const people = (assignees.data ?? []).map((a) => ({ value: a.id, label: nameOf(a.id) }))

  if (actions.length === 0) return null
  return (
    <section aria-labelledby="assign-title" className="flex flex-col gap-3">
      <h2 id="assign-title" className="text-lg font-bold">Quem trata de cada ação</h2>
      {assignees.isError && <p role="alert" className="text-sm font-semibold text-danger">{errorMessage(assignees.error)}</p>}
      <ul className="flex flex-col gap-2" aria-label="Atribuição das ações">
        {inOrder(actions).map((action) => (
          <AssignmentRow key={action.id} action={action} people={people} nameOf={nameOf} />
        ))}
      </ul>
    </section>
  )
}

function AssignmentRow({ action, people, nameOf }: {
  action: RoadmapAction
  people: { value: string; label: string }[]
  nameOf: (id: string) => string
}) {
  const toast = useToast()
  const assign = useAssignAction(action.id)
  const remind = useRemindAction(action.id)
  const [person, setPerson] = useState(action.assigneeId ?? '')
  const [dueDate, setDueDate] = useState('')

  const save = () => {
    assign.mutateAsync({ assigneeId: person, dueDate: dueDate || null })
      .then(() => toast.show('Ação atribuída.', 'success'))
      .catch((e: unknown) => toast.show(errorMessage(e), 'error'))
  }
  const sendReminder = () => {
    remind.mutateAsync(undefined)
      .then(() => toast.show(`Lembrete enviado a ${nameOf(action.assigneeId ?? '')}.`, 'success'))
      .catch((e: unknown) => {
        const tooSoon = e instanceof ApiError && e.problem?.code === REMINDER_TOO_SOON
        toast.show(tooSoon ? 'Esta pessoa já foi lembrada hoje.' : errorMessage(e), tooSoon ? 'info' : 'error')
      })
  }

  return (
    <li>
      <Card className="flex flex-col gap-3">
        <p className="text-sm font-bold">{action.title}</p>
        <div className="flex flex-wrap items-end gap-3">
          <div className="min-w-[200px] flex-1">
            <Select ariaLabel={`Pessoa responsável por: ${action.title}`} value={person} onChange={setPerson}
              placeholder="Escolher pessoa…" options={people} />
          </div>
          <DateInput ariaLabel={`Prazo de: ${action.title}`} value={dueDate} onChange={setDueDate} />
          <Button variant="secondary" icon={<UserPlus className="size-4" aria-hidden />} loading={assign.isPending}
            disabled={person === ''} aria-label={`Atribuir: ${action.title}`} onClick={save}>
            Atribuir
          </Button>
          {action.assigneeId && (
            <Button variant="secondary" icon={<Bell className="size-4" aria-hidden />} loading={remind.isPending}
              aria-label={`Lembrar: ${action.title}`} onClick={sendReminder}>
              Lembrar
            </Button>
          )}
        </div>
      </Card>
    </li>
  )
}
