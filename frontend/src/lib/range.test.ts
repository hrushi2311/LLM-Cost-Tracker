import { describe, expect, it } from 'vitest'
import { fromDate, isCurrentPeriod, parseDays, todayIn } from './range'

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

describe('isCurrentPeriod', () => {
  // 2026-12-01 00:01 in Kolkata is still 2026-11-30 in UTC.
  const now = new Date('2026-11-30T18:31:00Z')

  it('uses the tracker time zone for day and month periods', () => {
    expect(isCurrentPeriod('day', '2026-12-01', 'Asia/Kolkata', now)).toBe(true)
    expect(isCurrentPeriod('day', '2026-11-30', 'Asia/Kolkata', now)).toBe(false)
    expect(isCurrentPeriod('month', '2026-12-01', 'Asia/Kolkata', now)).toBe(true)
    expect(isCurrentPeriod('month', '2026-11-01', 'Asia/Kolkata', now)).toBe(false)
    expect(isCurrentPeriod('month', '2026-11-01', 'UTC', now)).toBe(true)
  })
})
