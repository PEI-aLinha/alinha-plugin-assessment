import { describe, expect, it } from 'vitest'
import { assessmentDetail, assessmentResults } from './test/fixtures'
import { buildResults, isBelow, levelLabel, levelReached } from './results'

describe('levelReached', () => {
  it('is the highest level whose controls and those below are all compliant', () => {
    expect(levelReached([
      { level: 'basic', status: 'compliant' },
      { level: 'substantial', status: 'compliant' },
      { level: 'high', status: 'gap' },
    ])).toBe('substantial')
  })

  it('is null when a basic control is not compliant, whatever the higher ones say', () => {
    expect(levelReached([
      { level: 'basic', status: 'partial' },
      { level: 'substantial', status: 'compliant' },
    ])).toBeNull()
  })

  it('skips a level the domain has no control of', () => {
    expect(levelReached([{ level: 'substantial', status: 'compliant' }])).toBe('substantial')
  })
})

describe('buildResults', () => {
  const view = buildResults(assessmentResults())

  it('groups the controls by QNRCS domain, in the questionnaire order', () => {
    expect(view.domains.map((d) => [d.name, d.currentLevel, d.compliant, d.total])).toEqual([
      ['Governação', 'substantial', 2, 2],
      ['Identificar', null, 0, 1],
      ['Proteger', null, 0, 1],
    ])
  })

  it('lists what is missing, gaps before partial controls', () => {
    expect(view.gaps.map((g) => [g.controlId, g.status, g.domain])).toEqual([
      ['PR.GA-3-B', 'gap', 'Proteger'],
      ['ID.GA-1-B', 'partial', 'Identificar'],
    ])
  })

  it("keeps the engine's overall levels and rounds the coverage", () => {
    expect(view.currentLevel).toBeNull()
    expect(view.targetLevel).toBe('substantial')
    expect(buildResults(assessmentResults({ coverage: 2 / 3 })).coveragePercent).toBe(67)
  })
})

describe('levels', () => {
  it("uses the catalogue's own label, then the NIS2 name, then the id", () => {
    const assessment = assessmentDetail()
    expect(levelLabel('basic', assessment)).toBe('Básico')
    expect(levelLabel('substantial', assessment)).toBe('Substancial')
    expect(levelLabel('high', assessment)).toBe('Elevado')
    expect(levelLabel('x', assessment)).toBe('x')
  })

  it('no level, or a lower one, is below the target', () => {
    expect(isBelow(null, 'basic')).toBe(true)
    expect(isBelow('basic', 'substantial')).toBe(true)
    expect(isBelow('substantial', 'substantial')).toBe(false)
    expect(isBelow('high', 'substantial')).toBe(false)
  })
})
