import { useState, type ReactNode } from 'react'
import { Button } from '@alinha/ui'

/** How many rows of a long list the side pane shows before «Mostrar mais». */
export const PANE_LIST_LIMIT = 8

/** The first {@link PANE_LIST_LIMIT} items, then a button that shows the rest: a 70-row list never fills the pane. */
export function ShowMore<T>({ items, children }: { items: readonly T[]; children: (shown: readonly T[]) => ReactNode }) {
  const [all, setAll] = useState(false)
  const hidden = items.length - PANE_LIST_LIMIT
  return (
    <>
      {children(all || hidden <= 0 ? items : items.slice(0, PANE_LIST_LIMIT))}
      {!all && hidden > 0 && (
        <Button variant="ghost" size="sm" className="mt-1 self-start" onClick={() => setAll(true)}>Mostrar mais ({hidden})</Button>
      )}
    </>
  )
}
