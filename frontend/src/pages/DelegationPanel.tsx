import { useState } from 'react'
import { errorMessage, fieldErrors, formatDate, useUserNames } from '@alinha/plugin-sdk'
import { Button, Card, Modal, useToast } from '@alinha/ui'
import type { AssessmentDetail, QuestionDelegation } from '../api'
import { useDelegateQuestion, useDelegations, useUndelegateQuestion } from '../assessmentQueries'
import { analystLabel, DelegationFields, useAnalysts } from './DelegationFields'

/**
 * The Designated Officer gives a question to an analyst of the team, or takes it back (assessment#4, FR08, US14).
 * The analyst gets it as a task and answers it on their own page; the answer then shows up here, as theirs.
 * Only shown to whoever holds `assessment:delegate`.
 */
export function DelegationPanel({ assessment, questionId }: { assessment: AssessmentDetail; questionId: string }) {
  const toast = useToast()
  const delegations = useDelegations(assessment.id, true)
  const delegation = delegations.data?.find((d) => d.questionId === questionId)
  const { nameOf } = useUserNames([delegation?.assigneeId])
  const undelegate = useUndelegateQuestion(assessment.id, questionId)
  const [editing, setEditing] = useState(false)
  const draft = assessment.status === 'draft'

  // Nothing to offer until it is known whether the question is delegated; a failure only hides the panel.
  if (!delegations.data) return null
  if (!delegation && !draft) return null

  const takeBack = () => {
    undelegate.mutateAsync(undefined)
      .then(() => toast.show('A pergunta deixou de estar delegada.', 'success'))
      .catch((error: unknown) => toast.show(errorMessage(error), 'error'))
  }

  return (
    <Card className="flex flex-wrap items-center gap-3 px-7 py-4 max-md:px-5">
      <p className="min-w-0 flex-1 text-[0.9375rem]">
        {delegation ? <Summary delegation={delegation} name={nameOf(delegation.assigneeId)} /> : 'Precisa de ajuda com esta pergunta? Pode pedi-la a um analista da sua equipa.'}
      </p>
      {draft && (
        <Button variant="secondary" onClick={() => setEditing(true)}>
          {delegation ? 'Pedir a outra pessoa' : 'Delegar a um analista'}
        </Button>
      )}
      {delegation && <Button variant="ghost" loading={undelegate.isPending} onClick={takeBack}>Retirar</Button>}
      {/* A new delegation (or none, after "Retirar") starts the form again: never the analyst just taken off. */}
      <DelegateModal key={`${delegation?.assigneeId ?? ''}|${delegation?.status ?? ''}|${delegation?.dueDate ?? ''}`}
        open={editing} onClose={() => setEditing(false)} assessmentId={assessment.id} questionId={questionId}
        current={delegation} />
    </Card>
  )
}

function Summary({ delegation, name }: { delegation: QuestionDelegation; name: string }) {
  if (delegation.status === 'done') return <>Pedida a <strong>{name}</strong>, que marcou a tarefa como feita.</>
  return (
    <>
      Pedida a <strong>{name}</strong>
      {delegation.dueDate ? `, para responder até ${formatDate(delegation.dueDate)}.` : '.'}
    </>
  )
}

function DelegateModal({ open, onClose, assessmentId, questionId, current }: {
  open: boolean
  onClose: () => void
  assessmentId: string
  questionId: string
  current?: QuestionDelegation
}) {
  const toast = useToast()
  const team = useAnalysts(open)
  const { analysts } = team
  const delegate = useDelegateQuestion(assessmentId, questionId)
  const [assignee, setAssignee] = useState(current?.status === 'open' ? current.assigneeId : '')
  const [dueDate, setDueDate] = useState(current?.dueDate ?? '')
  const [error, setError] = useState<string | undefined>()

  const close = () => { if (!delegate.isPending) { setError(undefined); onClose() } }
  const submit = () => {
    if (!assignee) { setError('Escolha um analista.'); return }
    delegate.mutateAsync({ assigneeId: assignee, dueDate: dueDate || null })
      .then(() => {
        const who = analysts.find((m) => m.id === assignee)
        toast.show(`Pergunta delegada${who ? ` a ${analystLabel(who)}` : ''}. Vai recebê-la nas suas tarefas.`, 'success')
        close()
      })
      .catch((e: unknown) => {
        const field = fieldErrors(e).assigneeId
        if (field) setError(field)
        else toast.show(errorMessage(e), 'error')
      })
  }

  return (
    <Modal open={open} onOpenChange={(o) => { if (!o) close() }} title="Delegar a pergunta"
      description="A pessoa escolhida recebe-a nas suas tarefas e só vê esta pergunta, não o resto da avaliação."
      footer={analysts.length > 0 && <>
        <Button variant="secondary" disabled={delegate.isPending} onClick={close}>Cancelar</Button>
        <Button loading={delegate.isPending} onClick={submit}>Delegar</Button>
      </>}>
      <DelegationFields team={team} assignee={assignee} dueDate={dueDate} onDueDate={setDueDate} error={error}
        onAssignee={(v) => { setAssignee(v); setError(undefined) }} />
    </Modal>
  )
}
