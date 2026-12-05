import { definePlugin } from '@alinha/plugin-sdk'
import { ClipboardCheck } from 'lucide-react'
import { AssessmentPage } from './pages/AssessmentPage'
import { QuestionPage } from './pages/QuestionPage'

/**
 * The plugin's frontend entry point. The shell reads this object and mounts
 * the routes and the menu — nothing to register by hand in the shell.
 *   area 'client'     → /org/:org/<path>
 *   area 'consultant' → /portfolio/:org/<path>
 * User-visible text (title, label) is in European Portuguese, plain language
 * (UI requirement in the technical report). Paths are in English.
 */
export default definePlugin({
  id: 'assessment',
  name: 'Assessment',
  routes: {
    client: [
      { path: 'assessment', handle: { title: 'Avaliação', resource: 'assessment', action: 'start' }, Component: AssessmentPage },
      { path: 'assessment/:assessmentId/questions/:questionId', handle: { title: 'Avaliação' }, Component: QuestionPage },
    ],
  },
  nav: [
    // `start` is held by the Designated Officer only: the analyst answers the questions of a task, not the assessment (alinha#209).
    { label: 'Avaliação', path: 'assessment', area: 'client', icon: ClipboardCheck, resource: 'assessment', action: 'start', order: 30, mobileOrder: 20 },
  ],
})
