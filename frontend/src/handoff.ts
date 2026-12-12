import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import type { components } from '@alinha/api-client'
import { useHost } from '@alinha/plugin-sdk'

/**
 * The client's conversation the assistant passed on to the consultant (plan: chat handoff). Typed here until the
 * root's `GET /api/assistant/conversations/active-handoff` is in the generated client.
 */
export interface ActiveHandoff {
  conversationId: string
  reason: 'requested' | 'low_confidence' | 'out_of_scope' | 'sensitive_topic'
  handedOffAt: string
}

export type HandoffConversation = components['schemas']['Conversation']
export type HandoffMessage = HandoffConversation['messages'][number]

export const ACTIVE_HANDOFF_PATH = '/assistant/conversations/active-handoff'
export const conversationPath = (id: string) => `/assistant/conversations/${id}`
export const replyPath = (id: string) => `${conversationPath(id)}/reply`
export const REPLY_MAX_LENGTH = 1000
/** How often an open review looks for new messages from the client. */
const POLL_MS = 5000

const ACTIVE_KEY = ['assessment', 'handoff', 'active'] as const
const conversationKey = (id: string) => ['assessment', 'handoff', 'conversation', id] as const

/** The handed-off conversation of the current organization, or null: the host answers 204, which is not data. */
export function useActiveHandoff() {
  const { api, tenantId } = useHost()
  return useQuery<ActiveHandoff | null>({
    queryKey: [...ACTIVE_KEY, tenantId],
    queryFn: async ({ signal }) => (await api<ActiveHandoff | undefined>(ACTIVE_HANDOFF_PATH, { signal })) ?? null,
  })
}

export function useHandoffConversation(id: string | undefined) {
  const { api } = useHost()
  return useQuery<HandoffConversation>({
    queryKey: conversationKey(id ?? ''),
    queryFn: ({ signal }) => api<HandoffConversation>(conversationPath(id ?? ''), { signal }),
    enabled: !!id,
    refetchInterval: POLL_MS,
    refetchIntervalInBackground: false,
  })
}

/** The consultant writes in the client's conversation; the answer is the conversation with the new message. */
export function useReplyToClient(id: string) {
  const { api } = useHost()
  const queryClient = useQueryClient()
  return useMutation<HandoffConversation, Error, string>({
    mutationFn: (text) =>
      api<HandoffConversation>(replyPath(id), {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ text } satisfies components['schemas']['ConsultantReplyRequest']),
      }),
    onSuccess: (conversation) => { queryClient.setQueryData(conversationKey(id), conversation) },
  })
}
