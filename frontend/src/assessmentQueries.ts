import { useState } from 'react'
import { useMutation, useQueryClient } from '@tanstack/react-query'
import { ApiError, useApiMutation, useApiQuery, useHost } from '@alinha/plugin-sdk'
import type { components } from '@alinha/api-client'
import {
  answerPath,
  assessmentPath,
  ASSESSMENTS_PATH,
  assignedAnswerPath,
  assignedQuestionPath,
  delegationPath,
  delegationsPath,
  KEYS,
  MEMBERS_PATH,
  checkAssigned,
  checkDetail,
  submitPath,
  type AnswerValue,
  type AssessmentDetail,
  type AssessmentPage,
  type AssessmentSummary,
  type AssignedQuestion,
  type DelegateQuestionRequest,
  type QuestionDelegation,
  type SavedAnswer,
  type StartAssessmentRequest,
} from './api'
import { RESULTS_KEY, resultsPath, type AssessmentResults } from './results'

type Member = components['schemas']['Member']

export function useAssessmentList() {
  return useApiQuery<AssessmentPage>(KEYS.list, ASSESSMENTS_PATH)
}

export function useAssessmentDetail(id: string | undefined) {
  return useApiQuery<AssessmentDetail>(KEYS.detail(id ?? ''), assessmentPath(id ?? ''), { enabled: !!id, select: checkDetail })
}

/** The answer changed since the version the page sent (as#38). */
export const ANSWER_CHANGED = 'ANSWER_CHANGED'

const ANSWER_VALUES: readonly string[] = ['yes', 'partial', 'no', 'unknown'] satisfies AnswerValue[]

/** A save refused with 409 `ANSWER_CHANGED`, whatever its body says (see [answerChangedProblem] for the body). */
export const isAnswerChanged = (error: unknown) => error instanceof ApiError && error.problem?.code === ANSWER_CHANGED

/**
 * The answer the server has, from the body of a 409 `ANSWER_CHANGED` (`AnswerChangedProblem` in the contract).
 * Null for any other error, and for a 409 whose body lacks these fields: then only a reload says what is saved.
 */
export function answerChangedProblem(error: unknown): { answer: AnswerValue; answeredAt: string; version: number } | null {
  if (!isAnswerChanged(error)) return null
  const { answer, answeredAt, version } = (error as ApiError).problem as Record<string, unknown>
  if (typeof answer !== 'string' || !ANSWER_VALUES.includes(answer)) return null
  if (typeof answeredAt !== 'string' || typeof version !== 'number') return null
  return { answer: answer as AnswerValue, answeredAt, version }
}

/**
 * The engine's results of one assessment. Only asked for once the consultant validated it: before that the client
 * is shown "em revisão" and no numbers (assessment#8, #9).
 */
export function useAssessmentResults(id: string | undefined, enabled: boolean) {
  return useApiQuery<AssessmentResults>(RESULTS_KEY(id ?? ''), resultsPath(id ?? ''), { enabled: !!id && enabled })
}

/** useApiQuery adds the path to the key: this is the full key of one assessment's detail. */
const detailKey = (id: string) => [...KEYS.detail(id), assessmentPath(id)]

export function useStartAssessment() {
  const queryClient = useQueryClient()
  return useApiMutation<StartAssessmentRequest, AssessmentDetail>({
    path: ASSESSMENTS_PATH,
    invalidates: [KEYS.list],
    onSuccess: (detail) => { queryClient.setQueryData(detailKey(detail.id), detail) },
  })
}

/**
 * Saves one answer, with the `version` of the answer the page showed. On success the cached assessment gets the answer
 * and the new progress in place, so the page does not reload the whole questionnaire after every click. When the
 * answer changed elsewhere since (409 `ANSWER_CHANGED`, as#38) the assessment is reloaded, so the page shows the
 * answer the server has.
 */
export function useSaveAnswer(assessmentId: string) {
  const queryClient = useQueryClient()
  return useApiMutation<{ questionId: string; answer: AnswerValue; version: number }, SavedAnswer>({
    method: 'PUT',
    path: ({ questionId }) => answerPath(assessmentId, questionId),
    invalidates: [KEYS.list],
    onSuccess: (saved) => {
      // The answer is stored either way. Without its new version the cache cannot be updated in place: reload it.
      const version = saved.version
      if (version === undefined) void queryClient.invalidateQueries({ queryKey: KEYS.detail(assessmentId) })
      else queryClient.setQueryData<AssessmentDetail>(detailKey(assessmentId), (old) => old && applySavedAnswer(old, { ...saved, version }))
    },
    onError: (error) => {
      if (isAnswerChanged(error)) {
        void queryClient.invalidateQueries({ queryKey: KEYS.detail(assessmentId) })
      }
    },
  })
}

/** The question delegated to the analyst (assessment#37); an analyst cannot read the whole assessment. */
export function useAssignedQuestion(assessmentId: string, questionId: string) {
  return useApiQuery<AssignedQuestion>(KEYS.assigned(assessmentId, questionId), assignedQuestionPath(assessmentId, questionId), {
    select: checkAssigned,
  })
}

/**
 * Saves the answer to the delegated question, with the `version` the page showed, and puts it in the cached question.
 * As in [useSaveAnswer], a 409 `ANSWER_CHANGED` reloads the question.
 */
export function useSaveAssignedAnswer(assessmentId: string, questionId: string) {
  const queryClient = useQueryClient()
  const key = [...KEYS.assigned(assessmentId, questionId), assignedQuestionPath(assessmentId, questionId)]
  return useApiMutation<{ answer: AnswerValue; version: number }, SavedAnswer>({
    method: 'PUT',
    path: assignedAnswerPath(assessmentId, questionId),
    onSuccess: (saved) => {
      // As in [useSaveAnswer]: stored either way; without the new version, reload instead of updating in place.
      const version = saved.version
      if (version === undefined) void queryClient.invalidateQueries({ queryKey: KEYS.assigned(assessmentId, questionId) })
      else queryClient.setQueryData<AssignedQuestion>(key, (old) =>
        old && { ...old, question: { ...old.question, answer: saved.answer, answeredAt: saved.answeredAt, version } })
    },
    onError: (error) => {
      if (isAnswerChanged(error)) {
        void queryClient.invalidateQueries({ queryKey: KEYS.assigned(assessmentId, questionId) })
      }
    },
  })
}

/**
 * The questions delegated to analysts (as#4). Only the Designated Officer may read them (`assessment:delegate`):
 * pass `enabled` false for anyone else, who gets an empty list.
 */
export function useDelegations(assessmentId: string | undefined, enabled: boolean) {
  return useApiQuery<QuestionDelegation[]>(KEYS.delegations(assessmentId ?? ''), delegationsPath(assessmentId ?? ''), {
    enabled: !!assessmentId && enabled,
  })
}

/** The organization's team, for the analyst to delegate to (the organization plugin's endpoint, `member:read`). */
export function useMembers(enabled: boolean) {
  return useApiQuery<Member[]>(KEYS.members, MEMBERS_PATH, { enabled })
}

/** Delegates one question to an analyst, or gives it to another one (as#4). */
export function useDelegateQuestion(assessmentId: string, questionId: string) {
  return useApiMutation<DelegateQuestionRequest, QuestionDelegation>({
    method: 'PUT',
    path: delegationPath(assessmentId, questionId),
    invalidates: [KEYS.delegations(assessmentId)],
  })
}

/**
 * Delegates several questions to the same analyst, one request each, in order. It stops at the first failure, which
 * would mostly hit the rest too, and says which ones went. Sending one again with the same analyst and date changes
 * nothing, so retrying is safe.
 */
export function useBulkDelegate(assessmentId: string) {
  const { api } = useHost()
  const queryClient = useQueryClient()
  const [progress, setProgress] = useState(0)
  const send = useMutation({
    mutationFn: async ({ questionIds, ...request }: DelegateQuestionRequest & { questionIds: string[] }) => {
      let done: string[] = []
      for (const questionId of questionIds) {
        setProgress(done.length + 1)
        try {
          await api(delegationPath(assessmentId, questionId), {
            method: 'PUT', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(request),
          })
        } catch (error) {
          return { done, error }
        }
        done = [...done, questionId]
      }
      return { done, error: undefined }
    },
    // Once for the whole batch. The assessment too: a question may have been answered meanwhile.
    onSettled: () => Promise.all([
      queryClient.invalidateQueries({ queryKey: KEYS.delegations(assessmentId) }),
      queryClient.invalidateQueries({ queryKey: KEYS.detail(assessmentId) }),
    ]),
  })
  return { send, progress }
}

/** Takes a delegated question back; the analyst can no longer open it (as#4). */
export function useUndelegateQuestion(assessmentId: string, questionId: string) {
  return useApiMutation<void, void>({
    method: 'DELETE',
    path: delegationPath(assessmentId, questionId),
    invalidates: [KEYS.delegations(assessmentId)],
  })
}

/**
 * Submits the assessment (assessment#5). The response is the summary, now `evaluated`: the cached detail takes
 * its status, so the page shows the answers as frozen at once. On an error (already submitted elsewhere, an
 * answer missing) the detail is reloaded, so the page does not keep offering a submit that cannot work.
 */
export function useSubmitAssessment(assessmentId: string) {
  const queryClient = useQueryClient()
  return useApiMutation<void, AssessmentSummary>({
    path: submitPath(assessmentId),
    invalidates: [KEYS.list],
    onSuccess: (summary) => {
      queryClient.setQueryData<AssessmentDetail>(detailKey(assessmentId), (old) =>
        old && { ...old, status: summary.status, updatedAt: summary.updatedAt })
    },
    onError: () => queryClient.invalidateQueries({ queryKey: KEYS.detail(assessmentId) }),
  })
}

/** The assessment with one saved answer applied (immutably). */
export function applySavedAnswer(assessment: AssessmentDetail, saved: SavedAnswer & { version: number }): AssessmentDetail {
  return {
    ...assessment,
    progress: saved.progress,
    updatedAt: saved.answeredAt > assessment.updatedAt ? saved.answeredAt : assessment.updatedAt,
    controls: assessment.controls.map((control) => ({
      ...control,
      questions: control.questions.map((q) =>
        q.id === saved.questionId ? { ...q, answer: saved.answer, answeredAt: saved.answeredAt, version: saved.version } : q),
    })),
  }
}
