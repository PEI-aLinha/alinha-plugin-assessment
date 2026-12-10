import { describe, expect, it } from 'vitest'
import { checkAssigned, checkDetail, type AssignedQuestion } from './api'
import { assessmentDetail, withoutVersion } from './test/fixtures'

/** The detail with its first question's `version` dropped. */
function detailWithoutOneVersion() {
  const detail = assessmentDetail()
  const [first, ...rest] = detail.controls
  const [question, ...others] = first.questions
  return { ...detail, controls: [{ ...first, questions: [withoutVersion(question), ...others] }, ...rest] }
}

describe('checkDetail', () => {
  it('passes a detail whose questions all have a version, 0 included', () => {
    const detail = assessmentDetail()
    expect(detail.controls.flatMap((c) => c.questions).some((q) => q.version === 0)).toBe(true)
    expect(checkDetail(detail)).toBe(detail)
  })

  it('fails on a missing version instead of reading it as unanswered', () => {
    expect(() => checkDetail(detailWithoutOneVersion())).toThrow(/no version for question/)
  })
})

describe('checkAssigned', () => {
  const question = assessmentDetail().controls[0].questions[0]
  const assigned = (q: object) => ({ question: q }) as AssignedQuestion

  it('passes a delegated question with its version', () => {
    const value = assigned(question)
    expect(checkAssigned(value)).toBe(value)
  })

  it('fails on a delegated question without a version', () => {
    expect(() => checkAssigned(assigned(withoutVersion(question)))).toThrow(/no version for question/)
  })
})
