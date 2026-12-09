import { definePlugin } from '@alinha/plugin-sdk'
import { ClipboardCheck, ClipboardList, ListOrdered } from 'lucide-react'
import { AssessmentPage } from './pages/AssessmentPage'
import { QuestionPage } from './pages/QuestionPage'
import { SectionPage } from './pages/SectionPage'
import { ResultsPage } from './pages/ResultsPage'
import { ReviewPage } from './pages/ReviewPage'
import { RoadmapPage } from './pages/RoadmapPage'

/**
 * The plugin's frontend entry point. The shell reads this object and mounts
 * the routes and the menu — nothing to register by hand in the shell.
 *   area 'client'     → /org/:org/<path>
 *   area 'consultant' → /portfolio/:org/<path>
 * User-visible text (title, label) is in European Portuguese, plain language
 * (UI requirement in the technical report). Paths are in English.
 *
 * The overview (start, progress, submit) is the Designated Officer's page: it needs `assessment:start`, which an
 * analyst lacks (alinha#209).
 *
 * The question route names no permission on purpose: it serves the Designated Officer (`assessment:answer`) and the
 * analyst a task delegates it to (`assessment:answer-assigned`), and a route takes only one permission. The page picks
 * the view on `assessment:read`, and the endpoints enforce each permission (assessment#37).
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
        path: 'assessment/:assessmentId/sections/:sectionId',
        handle: { title: 'Avaliação', resource: 'assessment', action: 'start' },
        Component: SectionPage,
      },
      {
        path: 'assessment/:assessmentId/questions/:questionId',
        handle: { title: 'Avaliação' },
        Component: QuestionPage,
      },
      // RF22: the client's people read the roadmap only once validated (the backend answers 409 before).
      { path: 'assessment/roadmap', handle: { title: 'Roadmap', resource: 'roadmap', action: 'read' }, Component: RoadmapPage },
    ],
    consultant: [
      // The consultant reviews the AI's proposed order and validates it (RF22).
      { path: 'assessment/roadmap', handle: { title: 'Roadmap', resource: 'roadmap', action: 'read' }, Component: RoadmapPage },
      // The consultant's review of one client's assessment: the AI's roadmap suggestions for now (FR21, FR22).
      { path: 'assessment/review', handle: { title: 'Revisão', resource: 'assessment', action: 'review' }, Component: ReviewPage },
    ],
  },
  nav: [
    // Gated on `start`, which only the Designated Officer holds (already so on main): the analyst answers the questions
    // of a task, not the assessment (alinha#209).
    { label: 'Avaliação', path: 'assessment', area: 'client', icon: ClipboardCheck, resource: 'assessment', action: 'start', order: 30, mobileOrder: 20 },
    { label: 'Revisão', path: 'assessment/review', area: 'consultant', icon: ClipboardList, resource: 'assessment', action: 'review', order: 30 },
    // RF22: the client reads it once validated, the consultant reviews and validates the AI's proposed order.
    { label: 'Roadmap', path: 'assessment/roadmap', area: 'client', icon: ListOrdered, resource: 'roadmap', action: 'read', order: 31 },
    { label: 'Roadmap', path: 'assessment/roadmap', area: 'consultant', icon: ListOrdered, resource: 'roadmap', action: 'read', order: 31 },
  ],
})
