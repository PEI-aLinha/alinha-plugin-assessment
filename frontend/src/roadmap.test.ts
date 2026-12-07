import { describe, expect, it } from 'vitest'
import { inOrder, orderNotice, type Roadmap, type RoadmapAction } from './roadmap'

const action = (id: string, rank: number): RoadmapAction =>
  ({ id, controlId: id, title: id, priority: 'low', owner: 'responsible', dueOn: null, baseRank: rank, rank, proposed: false })

const roadmap = (status: NonNullable<Roadmap['aiOrder']>['status'] | undefined, validated = false, actions = [action('a', 1)]): Roadmap => ({
  id: 'r', assessmentId: 'a', framework: 'nis2-qnrcs', generatedAt: '', validated, actions,
  aiOrder: status && { status, aiGenerated: true },
})

describe('orderNotice', () => {
  it.each([
    ['ready', false, 'ai'],
    ['ready', true, 'ai-validated'],
    ['pending', false, 'pending'],
    ['failed', false, 'failed'],
    ['unavailable', false, 'none'],
    ['failed', true, 'none'],
  ] as const)('%s, validated %s -> %s', (status, validated, expected) => {
    expect(orderNotice(roadmap(status, validated))).toBe(expected)
  })

  it('a backend without aiOrder, or an empty roadmap, says nothing', () => {
    expect(orderNotice(roadmap(undefined))).toBe('none')
    expect(orderNotice(roadmap('pending', false, []))).toBe('none')
  })
})

describe('inOrder', () => {
  it('sorts by rank without changing the list it is given', () => {
    const given = [action('b', 2), action('a', 1)]
    expect(inOrder(given).map((a) => a.id)).toEqual(['a', 'b'])
    expect(given.map((a) => a.id)).toEqual(['b', 'a'])
  })
})
