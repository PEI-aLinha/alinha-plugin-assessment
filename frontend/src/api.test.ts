import { describe, expect, it } from 'vitest'
import { versionOf } from './api'

describe('versionOf', () => {
  it('reads the version the server sent, 0 included', () => {
    expect(versionOf({ version: 0 })).toBe(0)
    expect(versionOf({ version: 3 })).toBe(3)
  })

  it('fails on a missing version instead of reading it as unanswered', () => {
    expect(() => versionOf({})).toThrow(/no version/)
  })
})
