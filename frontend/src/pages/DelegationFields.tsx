import { Link } from 'react-router'
import type { components } from '@alinha/api-client'
import { errorMessage, TIME_ZONE } from '@alinha/plugin-sdk'
import { DateInput, Field, Select } from '@alinha/ui'
import { useMembers } from '../assessmentQueries'

type Member = components['schemas']['Member']

/**
 * The organization plugin's team page, from a question or a section page
 * (`…/assessment/:assessmentId/{questions,sections}/:id`).
 */
const TEAM = '../../../../team'

/** Today in Lisbon, as `yyyy-mm-dd`: a due date cannot be earlier. */
const today = () => new Intl.DateTimeFormat('en-CA', { timeZone: TIME_ZONE }).format(new Date())

export const analystLabel = (member: Member) => member.name ?? member.email ?? 'Analista sem nome'

/** The team, loaded once `enabled`, and its analysts: the only people a question can be delegated to. */
export function useAnalysts(enabled: boolean) {
  const members = useMembers(enabled)
  return { members, analysts: (members.data ?? []).filter((m) => m.role === 'analyst') }
}

/** Whom to delegate to and by when, shared by the delegation of one question and of several. */
export function DelegationFields({ team, assignee, onAssignee, dueDate, onDueDate, error }: {
  team: ReturnType<typeof useAnalysts>
  assignee: string
  onAssignee: (assignee: string) => void
  dueDate: string
  onDueDate: (dueDate: string) => void
  error?: string
}) {
  const { members, analysts } = team
  return (
    <>
      {members.isPending && <p className="text-sm text-ink-soft">A carregar a equipa…</p>}
      {members.isError && <p role="alert" className="text-sm font-semibold text-danger">{errorMessage(members.error)}</p>}
      {members.data && analysts.length === 0 && (
        <p className="text-[0.9375rem]">
          Ainda não há analistas na sua equipa.{' '}
          <Link to={TEAM} relative="path" className="font-bold text-brand hover:underline">Convidar alguém na Equipa</Link>
        </p>
      )}
      {analysts.length > 0 && (
        <>
          <Field label="Analista" error={error}>
            {(props) => (
              <Select id={props.id} describedBy={props.describedBy} invalid={props.invalid} required value={assignee}
                onChange={onAssignee} options={analysts.map((m) => ({ value: m.id, label: analystLabel(m) }))} />
            )}
          </Field>
          <Field label="Responder até" optional>
            {(props) => <DateInput id={props.id} describedBy={props.describedBy} value={dueDate} onChange={onDueDate} min={today()} />}
          </Field>
        </>
      )}
    </>
  )
}
