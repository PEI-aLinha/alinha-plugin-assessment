import { definePlugin } from '@alinha/plugin-sdk'
import { ClipboardCheck } from 'lucide-react'
import { AssessmentPage } from './pages/AssessmentPage'
import { QuestionPage } from './pages/QuestionPage'
import { ResultsPage } from './pages/ResultsPage'

/**
 * The plugin's frontend entry point. The shell reads this object and mounts
 * the routes and the menu — nothing to register by hand in the shell.
 *   area 'client'     → /org/:org/<path>
 *   area 'consultant' → /portfolio/:org/<path>
 * User-visible text (title, label) is in European Portuguese, plain language
 * (UI requirement in the technical report). Paths are in English.
 *
 * The overview (start, progress, submit) is the Designated Officer's page: it needs `assessment:start`, which an
 * analyst lacks. An analyst still reaches the question a task delegates to them, which needs `assessment:answer`
 * (alinha#209).
 *
 * shortcut: `assessment:start` stands for the Designated Officer's profile, since only that permission separates it
 * from the analyst today, although the overview also shows progress and submits. Revisit it first when a read-only
 * review profile appears.
 */
export default definePlugin({
  id: 'assessment',
  name: 'Assessment',
  routes: {
    client: [
      { path: 'assessment', handle: { title: 'Avaliação', resource: 'assessment', action: 'start' }, Component: AssessmentPage },
      // The Designated Officer's results (#9): the same gate as the overview in assessment#42 (`assessment:start`,
      // which an analyst lacks), as every route must name its permission (alinha#209).
      { path: 'assessment/results', handle: { title: 'Resultados', resource: 'assessment', action: 'start' }, Component: ResultsPage },
      {
        path: 'assessment/:assessmentId/questions/:questionId',
        handle: { title: 'Avaliação', resource: 'assessment', action: 'answer' },
        Component: QuestionPage,
      },
    ],
  },
  nav: [
    { label: 'Avaliação', path: 'assessment', area: 'client', icon: ClipboardCheck, resource: 'assessment', action: 'start', order: 30 },
  ],
})
