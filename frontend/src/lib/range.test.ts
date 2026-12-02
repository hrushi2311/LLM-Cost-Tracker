import { describe, expect, it } from 'vitest'
import { fromDate, parseDays, todayIn } from './range'

describe('ranges', () => {
  const now = new Date('2026-11-14T20:00:00Z') // already Nov 15 in Kolkata (01:30)

  it('uses the tracker time zone for "today"', () => {
    expect(todayIn('UTC', now)).toBe('2026-11-14')
    expect(todayIn('Asia/Kolkata', now)).toBe('2026-11-15')
  })

  it('counts today as the last day of the range', () => {
    expect(fromDate(14, 'UTC', now)).toBe('2026-11-01')
    expect(fromDate(7, 'Asia/Kolkata', now)).toBe('2026-11-09')
    expect(fromDate(30, 'UTC', now)).toBe('2026-10-16')
  })

  it('only accepts the offered choices', () => {
    expect(parseDays('7')).toBe(7)
    expect(parseDays('13')).toBe(14)
    expect(parseDays(undefined, 30)).toBe(30)
  })
})
