import { renderHook, waitFor } from '@testing-library/react'
import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import type { ReactNode } from 'react'
import { describe, expect, it, vi } from 'vitest'
import { PluginHostContext, type PluginHost } from '@alinha/plugin-sdk'
import { AI_SUGGESTIONS_KEY, aiSuggestionsPath, useAiSuggestions, useDecideAiSuggestion, useRequestAiSuggestions } from './aiSuggestions'
import { ASSESSMENT_ID, aiSuggestionsNone, aiSuggestionsReady } from './test/fixtures'

function wrapper(api: PluginHost['api']) {
  const client = new QueryClient({ defaultOptions: { queries: { retry: false }, mutations: { retry: false } } })
  const host = { api } as PluginHost
  const Wrapper = ({ children }: { children: ReactNode }) => (
    <QueryClientProvider client={client}><PluginHostContext.Provider value={host}>{children}</PluginHostContext.Provider></QueryClientProvider>
  )
  return { Wrapper, client }
}

describe('aiSuggestions', () => {
  it('builds the path and the cache key of one assessment', () => {
    expect(aiSuggestionsPath(ASSESSMENT_ID)).toBe(`/assessment/assessments/${ASSESSMENT_ID}/ai-suggestions`)
    expect(AI_SUGGESTIONS_KEY(ASSESSMENT_ID)).toEqual(['assessment', 'ai-suggestions', ASSESSMENT_ID])
  })

  it('reads nothing without an id', () => {
    const api = vi.fn() as unknown as PluginHost['api']
    const { Wrapper } = wrapper(api)
    renderHook(() => useAiSuggestions(undefined), { wrapper: Wrapper })
    expect(api).not.toHaveBeenCalled()
  })

  it('requests with POST and no body, and the cache takes the response', async () => {
    const api = vi.fn(async () => aiSuggestionsReady) as unknown as PluginHost['api'] & ReturnType<typeof vi.fn>
    const { Wrapper, client } = wrapper(api)
    const { result } = renderHook(() => useRequestAiSuggestions(ASSESSMENT_ID), { wrapper: Wrapper })
    result.current.mutate()
    await waitFor(() => expect(result.current.isSuccess).toBe(true))
    expect(api).toHaveBeenCalledWith(aiSuggestionsPath(ASSESSMENT_ID), { method: 'POST' })
    expect(client.getQueryData([...AI_SUGGESTIONS_KEY(ASSESSMENT_ID), aiSuggestionsPath(ASSESSMENT_ID)])).toEqual(aiSuggestionsReady)
  })

  it('decides one item with PUT and the cache takes the response', async () => {
    const api = vi.fn(async () => aiSuggestionsReady) as unknown as PluginHost['api'] & ReturnType<typeof vi.fn>
    const { Wrapper, client } = wrapper(api)
    client.setQueryData([...AI_SUGGESTIONS_KEY(ASSESSMENT_ID), aiSuggestionsPath(ASSESSMENT_ID)], aiSuggestionsNone)
    const { result } = renderHook(() => useDecideAiSuggestion(ASSESSMENT_ID), { wrapper: Wrapper })
    result.current.mutate({ itemId: 'i1', decision: 'accepted' })
    await waitFor(() => expect(result.current.isSuccess).toBe(true))
    const [path, init] = api.mock.calls[0] as unknown as [string, RequestInit]
    expect(path).toBe(`${aiSuggestionsPath(ASSESSMENT_ID)}/items/i1`)
    expect(init.method).toBe('PUT')
    expect(JSON.parse(init.body as string)).toEqual({ decision: 'accepted' })
    expect(client.getQueryData([...AI_SUGGESTIONS_KEY(ASSESSMENT_ID), aiSuggestionsPath(ASSESSMENT_ID)])).toEqual(aiSuggestionsReady)
  })
})
