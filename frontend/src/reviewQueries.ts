import { useQueryClient } from '@tanstack/react-query'
import { useApiMutation, useApiQuery } from '@alinha/plugin-sdk'
import { KEYS, type AssessmentSummary } from './api'
import { ROADMAP_KEY, type RoadmapAction } from './roadmap'
import {
  ASSIGNEES_KEY,
  ASSIGNEES_PATH,
  assignmentPath,
  COMMENTS_KEY,
  commentsPath,
  remindPath,
  returnPath,
  type ReviewComment,
  type RoadmapAssignee,
} from './review'

/** The review thread of one assessment, oldest first; both sides read it. */
export function useReviewThread(assessmentId: string | undefined) {
  return useApiQuery<ReviewComment[]>(COMMENTS_KEY(assessmentId ?? ''), commentsPath(assessmentId ?? ''), { enabled: !!assessmentId })
}

export interface NewComment {
  body: string
  controlId?: string | null
  questionId?: string | null
}

export function useAddComment(assessmentId: string) {
  return useApiMutation<NewComment, ReviewComment>({
    path: commentsPath(assessmentId),
    invalidates: [COMMENTS_KEY(assessmentId)],
  })
}

/** "Devolver ao cliente": the assessment goes back to `draft`, and the stale results and plan are dropped from the cache. */
export function useReturnAssessment(assessmentId: string) {
  const queryClient = useQueryClient()
  return useApiMutation<{ comment: string }, AssessmentSummary>({
    path: returnPath(assessmentId),
    invalidates: [KEYS.list, KEYS.detail(assessmentId), COMMENTS_KEY(assessmentId), [...ROADMAP_KEY]],
    onSuccess: () => { void queryClient.removeQueries({ queryKey: [...ROADMAP_KEY] }) },
  })
}

/** The people of the client an action can be given to (consultant only). */
export function useAssignees(enabled: boolean) {
  return useApiQuery<RoadmapAssignee[]>([...ASSIGNEES_KEY], ASSIGNEES_PATH, { enabled })
}

export interface Assignment {
  assigneeId: string
  dueDate?: string | null
}

export function useAssignAction(actionId: string) {
  return useApiMutation<Assignment, RoadmapAction>({
    method: 'PUT',
    path: assignmentPath(actionId),
    invalidates: [[...ROADMAP_KEY]],
  })
}

export function useRemindAction(actionId: string) {
  return useApiMutation<void, { result: string }>({ path: remindPath(actionId) })
}
