import { useEffect, useRef } from 'react'
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import type { components } from '@alinha/api-client'
import { useHost } from '@alinha/plugin-sdk'

/** The client's conversation the assistant passed on to the consultant (plan: chat handoff). */
export type ActiveHandoff = components['schemas']['ActiveHandoff']
export type HandoffConversation = components['schemas']['Conversation']
export type HandoffMessage = HandoffConversation['messages'][number]
type Typing = components['schemas']['ConversationTyping']

export const ACTIVE_HANDOFF_PATH = '/assistant/conversations/active-handoff'
export const conversationPath = (id: string) => `/assistant/conversations/${id}`
export const replyPath = (id: string) => `${conversationPath(id)}/reply`
export const typingPath = (id: string) => `${conversationPath(id)}/typing`
export const REPLY_MAX_LENGTH = 1000
/** How often an open review looks for a new handoff and for new messages from the client. */
export const POLL_MS = 5000
/** How often it looks for «is writing…». */
export const TYPING_POLL_MS = 2000
/** The typing marker lives about 6 s on the server: ping at most this often. */
export const TYPING_PING_MS = 3000

const ACTIVE_KEY = ['assessment', 'handoff', 'active'] as const
const conversationKey = (id: string) => ['assessment', 'handoff', 'conversation', id] as const
const typingKey = (id: string) => ['assessment', 'handoff', 'typing', id] as const

/** The handed-off conversation of the current organization, or null: the host answers 204, which is not data. */
export function useActiveHandoff() {
  const { api, tenantId } = useHost()
  return useQuery<ActiveHandoff | null>({
    queryKey: [...ACTIVE_KEY, tenantId],
    queryFn: async ({ signal }) => (await api<ActiveHandoff | undefined>(ACTIVE_HANDOFF_PATH, { signal })) ?? null,
    refetchInterval: POLL_MS,
    refetchIntervalInBackground: false,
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
  const { api, tenantId } = useHost()
  const queryClient = useQueryClient()
  return useMutation<HandoffConversation, Error, string>({
    mutationFn: async (text) => {
      const conversation = await api<HandoffConversation>(replyPath(id), {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ text } satisfies components['schemas']['ConsultantReplyRequest']),
      })
      // Best effort: the marker would expire by itself in seconds, so a failure is not worth telling.
      void Promise.resolve(api(typingPath(id), { method: 'DELETE' })).catch(() => undefined)
      return conversation
    },
    onSuccess: (conversation) => {
      queryClient.setQueryData(conversationKey(id), conversation)
      void queryClient.invalidateQueries({ queryKey: [...ACTIVE_KEY, tenantId] })
    },
    // A refused reply usually means the conversation changed (handed back): look again instead of waiting for the poll.
    onError: () => {
      void queryClient.invalidateQueries({ queryKey: conversationKey(id) })
      void queryClient.invalidateQueries({ queryKey: [...ACTIVE_KEY, tenantId] })
    },
  })
}

/** Who else is writing in the conversation, polled while the tab is visible. */
export function useConversationTyping(id: string | undefined, enabled: boolean) {
  const { api } = useHost()
  return useQuery<Typing>({
    queryKey: typingKey(id ?? ''),
    queryFn: ({ signal }) => api<Typing>(typingPath(id ?? ''), { signal }),
    enabled: !!id && enabled,
    refetchInterval: TYPING_POLL_MS,
    refetchIntervalInBackground: false,
    retry: false,
  })
}

/** Returns a function to call on each keystroke: it tells the server the consultant is writing, at most every 3 s. */
export function useTypingPing(id: string): () => void {
  const { api } = useHost()
  const lastPing = useRef(0)
  useEffect(() => { lastPing.current = 0 }, [id])
  return () => {
    const now = Date.now()
    if (now - lastPing.current < TYPING_PING_MS) return
    lastPing.current = now
    void Promise.resolve(api(typingPath(id), { method: 'POST' })).catch(() => undefined)
  }
}
