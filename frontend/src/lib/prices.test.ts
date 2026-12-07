import { describe, expect, it } from 'vitest'
import { perMtok, priceBody, progressFraction, type PriceForm } from './prices'

const form = (over: Partial<PriceForm> = {}): PriceForm => ({
  provider: 'anthropic', model: 'claude-x', effectiveFrom: '2026-11-01', inputPerMtok: '3', outputPerMtok: '15',
  cacheReadPerMtok: '', cacheWritePerMtok: '', ...over,
})

describe('perMtok', () => {
  it('keeps the significant decimals of the API string', () => {
    expect(perMtok('2.500000')).toBe('$2.50')
    expect(perMtok('0.075000')).toBe('$0.075')
    expect(perMtok('0.005000')).toBe('$0.005')
    expect(perMtok('1250.000000')).toBe('$1,250.00')
    expect(perMtok(null)).toBe('')
  })
})

describe('progressFraction', () => {
  it('is examined over total, capped, and 1 when done', () => {
    const p = { state: 'running', all: false, total: 12001, examined: 5000, updated: 0, stillUnpriced: 0 } as const
    expect(progressFraction(p)).toBeCloseTo(0.4166, 3)
    expect(progressFraction({ ...p, total: 0 })).toBe(0)
    expect(progressFraction({ ...p, state: 'done', examined: 0 })).toBe(1)
    expect(progressFraction(null)).toBe(0)
  })
})

describe('priceBody', () => {
  it('builds the request, leaving out empty cache prices', () => {
    expect(priceBody(form({ cacheReadPerMtok: '0.30', model: ' claude-x ' }))).toEqual({
      body: { provider: 'anthropic', model: 'claude-x', effectiveFrom: '2026-11-01', inputPerMtok: '3',
        outputPerMtok: '15', cacheReadPerMtok: '0.30' },
    })
    expect(priceBody(form({ inputPerMtok: '$3' }))).toHaveProperty('body.inputPerMtok', '3')
  })
  it('explains what is wrong', () => {
    expect(priceBody(form({ model: 'has space' }))).toEqual({ error: 'Model names have no spaces.' })
    expect(priceBody(form({ outputPerMtok: '' }))).toEqual({ error: 'Output price is required.' })
    expect(priceBody(form({ inputPerMtok: '1.0000001' }))).toHaveProperty('error')
    expect(priceBody(form({ cacheWritePerMtok: '-1' }))).toHaveProperty('error')
    expect(priceBody(form({ effectiveFrom: '' }))).toHaveProperty('error')
  })
})
