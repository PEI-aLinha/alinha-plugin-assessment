import { useMutation, useQueryClient } from '@tanstack/react-query'
import type { components } from '@alinha/api-client'
import { useApiMutation, useApiQuery, useHost } from '@alinha/plugin-sdk'
import { assessmentPath } from './api'

export type AiSuggestions = components['schemas']['AiSuggestions']
export type AiSuggestionItem = components['schemas']['AiSuggestionItem']
type AiSuggestionDecisionBody = components['schemas']['AiSuggestionDecision']
export type AiSuggestionDecision = AiSuggestionDecisionBody['decision']

export const aiSuggestionsPath = (assessmentId: string) => `${assessmentPath(assessmentId)}/ai-suggestions`
export const AI_SUGGESTIONS_KEY = (assessmentId: string) => ['assessment', 'ai-suggestions', assessmentId] as const

/** useApiQuery adds the path to the key: this is the full key of one assessment's suggestions. */
const fullKey = (assessmentId: string) => [...AI_SUGGESTIONS_KEY(assessmentId), aiSuggestionsPath(assessmentId)]

/** The AI's suggested roadmap order (FR21, FR22). The consultant sees every item; `order` is the final order. */
export function useAiSuggestions(assessmentId: string | undefined) {
  return useApiQuery<AiSuggestions>(AI_SUGGESTIONS_KEY(assessmentId ?? ''), aiSuggestionsPath(assessmentId ?? ''), {
    enabled: !!assessmentId,
  })
}

/** Asks the AI for suggestions (no body). The response, `ready` or `unavailable`, goes into the cache. */
export function useRequestAiSuggestions(assessmentId: string) {
  const queryClient = useQueryClient()
  return useApiMutation<void, AiSuggestions>({
    path: aiSuggestionsPath(assessmentId),
    onSuccess: (suggestions) => { queryClient.setQueryData(fullKey(assessmentId), suggestions) },
  })
}

/**
 * The consultant accepts or rejects one suggestion; the response (with the new `order`) goes into the cache. Only
 * `{ decision }` is sent as the body: the item id belongs to the path, which `useApiMutation` cannot split from it.
 */
export function useDecideAiSuggestion(assessmentId: string) {
  const { api } = useHost()
  const queryClient = useQueryClient()
  return useMutation<AiSuggestions, Error, { itemId: string; decision: AiSuggestionDecision }>({
    mutationFn: ({ itemId, decision }) =>
      api<AiSuggestions>(`${aiSuggestionsPath(assessmentId)}/items/${itemId}`, {
        method: 'PUT',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ decision } satisfies AiSuggestionDecisionBody),
      }),
    onSuccess: (suggestions) => { queryClient.setQueryData(fullKey(assessmentId), suggestions) },
  })
}

/**
 * A new suggestion in place of the current one (FR22): discards it (`DELETE`, only while none of its items is accepted)
 * and asks the AI again (`POST`). The answer, `ready` or `unavailable`, goes into the cache. If the request fails after
 * the discard, the cache is refreshed so the page shows that there is no suggestion any more.
 */
export function useReplaceAiSuggestions(assessmentId: string) {
  const { api } = useHost()
  const queryClient = useQueryClient()
  return useMutation<AiSuggestions, Error, void>({
    mutationFn: async () => {
      await api<AiSuggestions>(aiSuggestionsPath(assessmentId), { method: 'DELETE' })
      return api<AiSuggestions>(aiSuggestionsPath(assessmentId), { method: 'POST' })
    },
    onSuccess: (suggestions) => { queryClient.setQueryData(fullKey(assessmentId), suggestions) },
    onError: () => { void queryClient.invalidateQueries({ queryKey: fullKey(assessmentId) }) },
  })
}
