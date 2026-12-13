import { fireEvent, render, screen } from '@testing-library/react'
import { describe, expect, it } from 'vitest'
import { PANE_LIST_LIMIT, ShowMore } from './ShowMore'

const items = (n: number) => Array.from({ length: n }, (_, i) => `item ${i + 1}`)
const list = (shown: readonly string[]) => <ul>{shown.map((s) => <li key={s}>{s}</li>)}</ul>

describe('ShowMore', () => {
  it('shows the first rows and a button for the rest, which shows them all', () => {
    render(<ShowMore items={items(PANE_LIST_LIMIT + 4)}>{list}</ShowMore>)

    expect(screen.getAllByRole('listitem')).toHaveLength(PANE_LIST_LIMIT)
    fireEvent.click(screen.getByRole('button', { name: 'Mostrar mais (4)' }))
    expect(screen.getAllByRole('listitem')).toHaveLength(PANE_LIST_LIMIT + 4)
    expect(screen.queryByRole('button')).toBeNull()
  })

  it('has no button when the list fits', () => {
    render(<ShowMore items={items(3)}>{list}</ShowMore>)

    expect(screen.getAllByRole('listitem')).toHaveLength(3)
    expect(screen.queryByRole('button')).toBeNull()
  })
})
