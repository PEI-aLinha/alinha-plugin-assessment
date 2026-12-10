import { Card } from '@alinha/ui'
import type { QuestionnaireControl } from '../api'
import { ANSWER_LABEL } from '../questionnaire'

/** The client's answers, read only, for the consultant to check before validating. One closed block per control. */
export function ClientAnswers({ controls }: { controls: readonly QuestionnaireControl[] }) {
  return (
    <section aria-labelledby="answers-title" className="flex flex-col gap-3">
      <h2 id="answers-title" className="text-lg font-bold">Respostas do cliente</h2>
      <Card className="flex flex-col divide-y divide-line-soft p-0">
        {controls.map((control) => (
          <details key={control.id} className="px-5 py-3">
            <summary className="cursor-pointer text-sm font-bold">{control.title}</summary>
            <ul className="mt-3 flex flex-col gap-3">
              {control.questions.map((q) => (
                <li key={q.id} className="flex flex-wrap items-start justify-between gap-2 text-sm">
                  <span className="min-w-0 flex-1">{q.text}</span>
                  <strong>{q.answer ? ANSWER_LABEL[q.answer] : 'Sem resposta'}</strong>
                </li>
              ))}
            </ul>
          </details>
        ))}
      </Card>
    </section>
  )
}
