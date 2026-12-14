import { useEffect, useLayoutEffect, useRef } from 'react'

/**
 * Reads a query again when its window gets focus. TanStack Query v5 refetches only on `visibilitychange`, which never
 * fires for two windows side by side: a page left open in one would keep showing an answer another window changed.
 * `cancelRefetch: false` joins a read already on its way (switching tabs fires both events) instead of restarting it.
 */
export function useRefetchOnWindowFocus(refetch: (options: { cancelRefetch: boolean }) => Promise<unknown>): void {
  const latest = useRef(refetch)
  useLayoutEffect(() => { latest.current = refetch })
  useEffect(() => {
    const onFocus = () => {
      if (document.visibilityState === 'visible') void latest.current({ cancelRefetch: false })
    }
    window.addEventListener('focus', onFocus)
    return () => window.removeEventListener('focus', onFocus)
  }, [])
}
