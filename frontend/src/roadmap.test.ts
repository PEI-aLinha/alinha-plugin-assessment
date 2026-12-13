import { describe, expect, it } from 'vitest'
import { inOrder, type RoadmapAction } from './roadmap'

const action = (id: string, rank: number): RoadmapAction =>
  ({ id, controlId: id, title: id, priority: 'low', owner: 'responsible', dueOn: null, baseRank: rank, rank, proposed: false, legalReferences: [], evidence: [], linkedRisks: [] })

describe('inOrder', () => {
  it('sorts by rank without changing the list it is given', () => {
    const given = [action('b', 2), action('a', 1)]
    expect(inOrder(given).map((a) => a.id)).toEqual(['a', 'b'])
    expect(given.map((a) => a.id)).toEqual(['b', 'a'])
  })
})
