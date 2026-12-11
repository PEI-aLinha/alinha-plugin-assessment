import { useEffect, useRef } from 'react'
import { Link, useLocation } from 'react-router'
import { ChevronRight } from 'lucide-react'
import { Badge, Checkbox } from '@alinha/ui'
import { ANSWER_LABEL, type buildQuestionnaire } from '../questionnaire'
import { VerificationBadge } from './Verification'

const questionLink = (questionId: string) => `../../questions/${encodeURIComponent(questionId)}`

/** What a question page passes back, so the list can put the focus on the question the person left. */
export interface SectionReturn {
  fromQuestion?: string
}

/** The questions the person is picking to delegate. Answered ones cannot be picked. */
export interface Selection {
  selected: ReadonlySet<string>
  onToggle: (questionId: string) => void
}

export function QuestionList({ label, steps, waitingOn, selection }: {
  label: string
  steps: ReturnType<typeof buildQuestionnaire>['steps']
  /** The name of the analyst a question is delegated to, while it is open. */
  waitingOn: (questionId: string) => string | undefined
  /** Present only for whoever can delegate several questions at once. */
  selection?: Selection
}) {
  const { state } = useLocation() as { state: SectionReturn | null }
  const returning = useRef<HTMLAnchorElement>(null)
  // Coming back from a question: the focus goes to its row, not to the top of the page.
  useEffect(() => { returning.current?.focus() }, [])

  return (
    <ol aria-label={label} className="overflow-hidden rounded-[14px] border border-line-soft bg-paper">
      {steps.map(({ question, control, waiting }, index) => (
        <li key={question.id} className="flex items-stretch border-b border-line-soft last:border-b-0 hover:bg-paper-soft">
          {selection && (
            // Beside the link, never inside it. Answered rows keep the space, so the texts stay aligned.
            <div className="flex w-12 shrink-0 items-center justify-end">
              {!question.answer && (
                <Checkbox checked={selection.selected.has(question.id)} onChange={() => selection.onToggle(question.id)}
                  label={<span className="sr-only">Selecionar a pergunta {index + 1}: {question.text}</span>} />
              )}
            </div>
          )}
          <Link to={questionLink(question.id)} relative="path" data-question={question.id}
            ref={state?.fromQuestion === question.id ? returning : undefined}
            className="group flex min-w-0 flex-1 items-center gap-4 px-5 py-4 focus-visible:outline-offset-[-2px]">
            <span className="min-w-0 flex-1">
              <span className="block text-[0.75rem] font-bold uppercase tracking-wide text-muted">Pergunta {index + 1}{control.technical && ' · técnica'}</span>
              <span className="mt-0.5 block text-[0.9375rem] font-semibold text-ink">{question.text}</span>
            </span>
            <VerificationBadge verification={question.verification} answer={question.answer} />
            {question.answer
              ? <Badge tone="signal">{ANSWER_LABEL[question.answer]}</Badge>
              : waiting
                ? <Badge tone="outline">Delegada a {waitingOn(question.id)}</Badge>
                : <Badge tone="outline">Por responder</Badge>}
            <ChevronRight className="size-4 shrink-0 text-ink-soft transition-transform group-hover:translate-x-0.5" aria-hidden />
          </Link>
        </li>
      ))}
    </ol>
  )
}
