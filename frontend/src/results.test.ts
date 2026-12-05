import { describe, expect, it } from 'vitest'
import { assessmentDetail, assessmentResults } from './test/fixtures'
import { buildResults, levelLabel } from './results'

describe('buildResults', () => {
  const view = buildResults(assessmentResults())

  it('groups the controls by QNRCS domain, in the questionnaire order', () => {
    expect(view.domains.map((d) => [d.name, d.compliant, d.total, d.gaps.length])).toEqual([
      ['Governação', 2, 2, 0],
      ['Identificar', 0, 1, 1],
      ['Proteger', 0, 1, 1],
    ])
  })

  it('puts a control of an unknown area under "Outras", last', () => {
    const results = assessmentResults({
      controls: [
        { controlId: 'XX.ZZ-1-B', title: 'Controlo de outro catálogo', level: 'basic', status: 'gap' },
        { controlId: 'GR.CO-3-B', title: 'Requisitos legais conhecidos', level: 'basic', status: 'compliant' },
      ],
    })
    expect(buildResults(results).domains.map((d) => [d.id, d.name, d.total])).toEqual([
      ['GR', 'Governação', 1],
      ['OTHER', 'Outras', 1],
    ])
  })

  it('lists what is missing, gaps before partial controls', () => {
    expect(view.gaps.map((g) => [g.controlId, g.status, g.domain])).toEqual([
      ['PR.GA-3-B', 'gap', 'Proteger'],
      ['ID.GA-1-B', 'partial', 'Identificar'],
    ])
  })

  it("keeps the engine's overall levels and coverage", () => {
    expect(view.currentLevel).toBeNull()
    expect(view.targetLevel).toBe('substantial')
    expect(view.meetsTarget).toBe(false)
    expect(buildResults(assessmentResults({ coverage: 2 / 3 })).coverage).toBe(2 / 3)
    expect(buildResults(assessmentResults({ currentLevel: 'substantial' })).meetsTarget).toBe(true)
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
})
