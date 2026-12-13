import { describe, expect, it } from 'vitest'
import { pathThrough, progressPercent } from './roadmapPath'

describe('roadmapPath', () => {
  it('draws nothing for fewer than two points', () => {
    expect(pathThrough([])).toBe('')
    expect(pathThrough([{ x: 1, y: 1 }])).toBe('')
  })

  it('draws one curve per stretch', () => {
    const d = pathThrough([{ x: 0, y: 0 }, { x: 10, y: 4 }, { x: 20, y: 0 }])
    expect(d.startsWith('M 0 0')).toBe(true)
    expect(d.match(/C/g)).toHaveLength(2)
  })

  it('makes solid only what the done actions at the head cover', () => {
    expect(progressPercent([{ status: 'todo' }, { status: 'todo' }])).toBe(0)
    expect(progressPercent([{ status: 'done' }, { status: 'todo' }, { status: 'todo' }])).toBe(25)
    expect(progressPercent([{ status: 'todo' }, { status: 'done' }])).toBe(0)
    expect(progressPercent([{ status: 'done' }])).toBe(0)
  })
})
