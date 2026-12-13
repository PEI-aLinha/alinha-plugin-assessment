import type { components } from '@alinha/api-client'
import { assessmentPath } from './api'

/** The consultant's review conversation with the client (item 15): types, paths and small rules. */
export type ReviewComment = components['schemas']['ReviewComment']
export type RoadmapAssignee = components['schemas']['RoadmapAssignee']

export const commentsPath = (assessmentId: string) => `${assessmentPath(assessmentId)}/comments`
export const returnPath = (assessmentId: string) => `${assessmentPath(assessmentId)}/return`
export const COMMENTS_KEY = (assessmentId: string) => ['assessment', 'comments', assessmentId] as const

export const ASSIGNEES_PATH = '/assessment/roadmap/assignees'
export const ASSIGNEES_KEY = ['assessment', 'assignees'] as const
export const assignmentPath = (actionId: string) => `/assessment/roadmap/actions/${actionId}/assignment`
export const remindPath = (actionId: string) => `/assessment/roadmap/actions/${actionId}/remind`

export const MAX_COMMENT = 1000

/** The reason of the latest return, if the assessment was given back and nothing was returned after it. */
export function latestReturn(thread: readonly ReviewComment[]): ReviewComment | undefined {
  return [...thread].reverse().find((c) => c.kind === 'returned')
}

/** What the person sees as the author: the side, since names come from the directory only when they are asked for. */
export const SIDE_LABEL: Record<ReviewComment['side'], string> = {
  consultant: 'Equipa de consultoria',
  client: 'Organização',
}

/** The code the backend answers a reminder with when the person was already reminded today. */
export const REMINDER_TOO_SOON = 'REMINDER_TOO_SOON'
export const NOBODY_TO_REMIND = 'NOBODY_TO_REMIND'
