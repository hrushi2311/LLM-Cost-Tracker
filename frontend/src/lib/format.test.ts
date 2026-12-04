import { describe, expect, it } from 'vitest'
import { agentLabel, ago, change, compact, count, dateRange, duration, limit, modelSummary, money, percent, used } from './format'

describe('money', () => {
  it('shows cents for a dollar or more', () => {
    expect(money('412.86000000')).toBe('$412.86')
    expect(money('1234.5')).toBe('$1,234.50')
  })
  it('keeps significant digits for small amounts', () => {
    expect(money('0.07050000')).toBe('$0.0705')
    expect(money('0.05900000')).toBe('$0.059')
    expect(money('0.00030000')).toBe('$0.0003')
    expect(money('0.25')).toBe('$0.25')
  })
  it('handles zero and missing values', () => {
    expect(money('0.00000000')).toBe('$0.00')
    expect(money(null)).toBe('—')
  })
})

describe('numbers', () => {
  it('formats counts and compact token figures', () => {
    expect(count(48215)).toBe('48,215')
    expect(compact(71_200_000)).toBe('71.2M')
    expect(compact(9_800_000)).toBe('9.8M')
    expect(compact(22_500)).toBe('22.5K')
    expect(compact(980)).toBe('980')
  })
  it('formats percentages and changes', () => {
    expect(percent('0.4170')).toBe('42%')
    expect(percent('0.0040')).toBe('0.4%')
    expect(percent('0.4170', 1)).toBe('41.7%')
    expect(percent(null)).toBe('—')
    expect(change('0.1800')).toBe('+18%')
    expect(change('-0.0400')).toBe('-4.0%')
  })
  it('formats limits', () => {
    expect(limit('1000.00')).toBe('$1,000')
    expect(limit('12.50')).toBe('$12.50')
  })
})

describe('time', () => {
  it('formats durations', () => {
    expect(duration(850)).toBe('850 ms')
    expect(duration(9400)).toBe('9.4 s')
    expect(duration(2000)).toBe('2 s')
    expect(duration(125_000)).toBe('2 min 5 s')
  })
  it('formats relative times', () => {
    const now = Date.parse('2026-11-14T12:00:00Z')
    expect(ago('2026-11-14T11:59:57Z', now)).toBe('3s ago')
    expect(ago('2026-11-14T11:55:00Z', now)).toBe('5 min ago')
    expect(ago('2026-11-11T12:00:00Z', now)).toBe('3 days ago')
    expect(ago(null, now)).toBe('never')
  })
  it('formats half-open date ranges in the tracker zone', () => {
    expect(dateRange('2026-11-01T00:00:00Z', '2026-11-15T00:00:00Z')).toBe('Nov 1 – 14, 2026')
    expect(dateRange('2026-10-28T00:00:00Z', '2026-11-11T00:00:00Z')).toBe('Oct 28 – Nov 10, 2026')
    // Kolkata: the range starts at 18:30 UTC the day before.
    expect(dateRange('2026-10-31T18:30:00Z', '2026-11-14T18:30:00Z', 'Asia/Kolkata')).toBe('Nov 1 – 14, 2026')
  })
})

describe('agentLabel', () => {
  it('prefers the display name and shows fingerprints as agent·xxxx', () => {
    expect(agentLabel({ name: 'agent-a3f9', displayName: null })).toBe('agent·a3f9')
    expect(agentLabel({ name: 'agent-a3f9', displayName: 'Email drafter' })).toBe('Email drafter')
    expect(agentLabel({ name: 'summary-agent' })).toBe('summary-agent')
    expect(agentLabel({ name: null })).toBe('(deleted agent)')
  })
})

describe('modelSummary', () => {
  it('shows two models and folds the rest into "+N more"', () => {
    expect(modelSummary(['a', 'b', 'c', 'd', 'e'])).toEqual({ shown: ['a', 'b'], rest: ['c', 'd', 'e'] })
  })
  it('never hides just one model', () => {
    expect(modelSummary(['a', 'b', 'c'])).toEqual({ shown: ['a', 'b', 'c'], rest: [] })
    expect(modelSummary(['a'])).toEqual({ shown: ['a'], rest: [] })
    expect(modelSummary([])).toEqual({ shown: [], rest: [] })
  })
  it('shows unknown models as ?', () => {
    expect(modelSummary([null, 'b'])).toEqual({ shown: ['?', 'b'], rest: [] })
  })
})

describe('used', () => {
  it('caps absurd budget use for display', () => {
    expect(used('0.4100')).toBe('41%')
    expect(used('2377.6400')).toBe('>999%')
    expect(used('9.9900')).toBe('999%')
  })
})
