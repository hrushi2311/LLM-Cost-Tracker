// Price table helpers for Settings. Prices arrive as decimal strings (USD per million tokens, 6 decimals).
import type { RecomputeProgress } from '../api/types'

/** Seed rows start on this date: "baseline", meaning the first known price also covers older calls. */
export const BASELINE_DATE = '2000-01-01'

/** "2.500000" -> "$2.50", "0.075000" -> "$0.075", "0.005000" -> "$0.005"; empty -> "". No float arithmetic. */
export function perMtok(value: string | null | undefined): string {
  if (value === null || value === undefined || value === '') return ''
  const [whole, frac = ''] = value.split('.')
  const trimmed = frac.replace(/0+$/, '')
  const decimals = trimmed.length < 2 ? trimmed.padEnd(2, '0') : trimmed
  return '$' + Number(whole).toLocaleString('en-US') + '.' + decimals
}

/** Share of the recompute done, 0..1. The total is fixed when the recompute starts. */
export function progressFraction(p: RecomputeProgress | null | undefined): number {
  if (!p) return 0
  if (p.state === 'done') return 1
  if (!p.total) return 0
  return Math.min(1, p.examined / p.total)
}

export interface PriceForm {
  provider: string
  model: string
  effectiveFrom: string
  inputPerMtok: string
  outputPerMtok: string
  cacheReadPerMtok: string
  cacheWritePerMtok: string
}

const PRICE = /^\d{1,6}(\.\d{1,6})?$/

/** Checks a price form; returns the request body, or the first problem as a sentence. */
export function priceBody(f: PriceForm): { body: Record<string, string> } | { error: string } {
  const model = f.model.trim()
  if (!f.provider) return { error: 'Choose a provider.' }
  if (!model) return { error: 'Enter the model name exactly as your app sends it.' }
  if (/\s/.test(model)) return { error: 'Model names have no spaces.' }
  if (!/^\d{4}-\d{2}-\d{2}$/.test(f.effectiveFrom)) return { error: 'Choose the date the price applies from.' }
  const body: Record<string, string> = { provider: f.provider, model, effectiveFrom: f.effectiveFrom }
  const fields: [keyof PriceForm, string, boolean][] = [
    ['inputPerMtok', 'Input', true],
    ['outputPerMtok', 'Output', true],
    ['cacheReadPerMtok', 'Cache read', false],
    ['cacheWritePerMtok', 'Cache write', false],
  ]
  for (const [key, label, required] of fields) {
    const v = f[key].trim().replace(/^\$/, '')
    if (!v) {
      if (required) return { error: `${label} price is required.` }
      continue
    }
    if (!PRICE.test(v)) return { error: `${label} price must be a number in USD per million tokens, up to 6 decimals.` }
    body[key] = v
  }
  return { body }
}
