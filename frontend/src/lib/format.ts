// Display formatting. Inputs are the API's decimal strings and ISO instants; nothing here does arithmetic on money
// beyond what is needed to display it.

const integer = new Intl.NumberFormat('en-US')

/** "$412.86" for amounts of a dollar or more; small amounts keep significant digits ("$0.0705", "$0.0003"). */
export function money(value: string | number | null | undefined): string {
  if (value === null || value === undefined || value === '') return '—'
  const n = typeof value === 'number' ? value : Number(value)
  if (!Number.isFinite(n)) return '—'
  if (n === 0) return '$0.00'
  const abs = Math.abs(n)
  const sign = n < 0 ? '-' : ''
  if (abs >= 1) {
    return sign + '$' + abs.toLocaleString('en-US', { minimumFractionDigits: 2, maximumFractionDigits: 2 })
  }
  if (abs >= 0.1) {
    return sign + '$' + abs.toFixed(2)
  }
  if (abs >= 0.01) {
    return sign + '$' + abs.toFixed(4).replace(/0{1,2}$/, '')
  }
  return sign + '$' + abs.toPrecision(2).replace(/0+$/, '')
}

/** Budget limits: "$1,000", "$250", "$12.50". */
export function limit(value: string | number | null | undefined): string {
  if (value === null || value === undefined) return '—'
  const n = Number(value)
  return '$' + n.toLocaleString('en-US', { minimumFractionDigits: n % 1 === 0 ? 0 : 2, maximumFractionDigits: 2 })
}

export function count(n: number | null | undefined): string {
  return n === null || n === undefined ? '—' : integer.format(n)
}

/** "71.2M", "9.8M", "22.5K", "980". */
export function compact(n: number | null | undefined): string {
  if (n === null || n === undefined) return '—'
  const abs = Math.abs(n)
  if (abs >= 1e9) return trim(n / 1e9) + 'B'
  if (abs >= 1e6) return trim(n / 1e6) + 'M'
  if (abs >= 1e4) return trim(n / 1e3) + 'K'
  return integer.format(n)
}

function trim(x: number): string {
  return x.toFixed(1).replace(/\.0$/, '')
}

/** A fraction string ("0.4170") as a percentage: "41.7%"; under 1 % keeps one decimal ("0.4%"). */
export function percent(fraction: string | number | null | undefined, digits?: number): string {
  if (fraction === null || fraction === undefined || fraction === '') return '—'
  const p = Number(fraction) * 100
  const d = digits ?? (Math.abs(p) >= 10 ? 0 : 1)
  return p.toFixed(d) + '%'
}

/** "+18%" / "-4%" from a change fraction. */
export function change(fraction: string | null | undefined): string {
  if (fraction === null || fraction === undefined) return ''
  const p = Number(fraction) * 100
  return (p > 0 ? '+' : '') + p.toFixed(Math.abs(p) >= 10 ? 0 : 1) + '%'
}

/** "9.4 s", "850 ms", "2 min 5 s". */
export function duration(ms: number): string {
  if (ms < 1000) return `${Math.round(ms)} ms`
  if (ms < 60_000) return `${(ms / 1000).toFixed(1).replace(/\.0$/, '')} s`
  const m = Math.floor(ms / 60_000)
  const s = Math.round((ms % 60_000) / 1000)
  return s ? `${m} min ${s} s` : `${m} min`
}

/** "3s ago", "5 min ago", "2 h ago", "3 days ago". */
export function ago(iso: string | null | undefined, now: number = Date.now()): string {
  if (!iso) return 'never'
  const sec = Math.max(0, Math.round((now - Date.parse(iso)) / 1000))
  if (sec < 60) return `${sec}s ago`
  if (sec < 3600) return `${Math.floor(sec / 60)} min ago`
  if (sec < 86_400) return `${Math.floor(sec / 3600)} h ago`
  const d = Math.floor(sec / 86_400)
  return `${d} day${d === 1 ? '' : 's'} ago`
}

const monthDay = (tz: string) => new Intl.DateTimeFormat('en-US', { month: 'short', day: 'numeric', timeZone: tz })

/** "Nov 1 – 14, 2026" or "Oct 28 – Nov 10, 2026" for [from, to) shown in the tracker's zone. */
export function dateRange(fromIso: string, toIso: string, tz = 'UTC'): string {
  const from = new Date(fromIso)
  const to = new Date(Date.parse(toIso) - 1) // the range is half-open
  const parts = (d: Date) =>
    Object.fromEntries(
      new Intl.DateTimeFormat('en-US', { month: 'short', day: 'numeric', year: 'numeric', timeZone: tz })
        .formatToParts(d)
        .map((p) => [p.type, p.value]),
    )
  const a = parts(from)
  const b = parts(to)
  if (a.year !== b.year) return `${a.month} ${a.day}, ${a.year} – ${b.month} ${b.day}, ${b.year}`
  if (a.month === b.month) return `${a.month} ${a.day} – ${b.day}, ${b.year}`
  return `${a.month} ${a.day} – ${b.month} ${b.day}, ${b.year}`
}

/** "Nov 7" */
export function shortDate(iso: string, tz = 'UTC'): string {
  return monthDay(tz).format(new Date(iso))
}

/** "Nov 14, 18:52" */
export function dateTime(iso: string, tz = 'UTC'): string {
  return new Intl.DateTimeFormat('en-US', {
    month: 'short', day: 'numeric', hour: '2-digit', minute: '2-digit', hour12: false, timeZone: tz,
  }).format(new Date(iso))
}

/** The name an agent is shown under: its display name, else the slug; unnamed fingerprints as "agent·a3f9". */
export function agentLabel(a: { name: string | null; displayName?: string | null }): string {
  if (a.displayName) return a.displayName
  if (!a.name) return '(deleted agent)'
  return a.name.startsWith('agent-') ? 'agent·' + a.name.slice('agent-'.length) : a.name
}

export const SOURCE_LABELS: Record<string, string> = {
  path: 'URL path',
  header: 'Header',
  fingerprint: 'Fingerprint',
  unattributed: 'Unattributed',
}

export function providerLabel(provider: string): string {
  if (provider === 'openai') return 'OpenAI'
  if (provider === 'anthropic') return 'Anthropic'
  return provider
}

/**
 * A short model list for a table cell: the first `max` names (the API lists them by cost, highest first) and the
 * rest, which the cell shows as "+N more". Unknown models (null) are shown as "?".
 */
export function modelSummary(models: (string | null)[], max = 2): { shown: string[]; rest: string[] } {
  const names = models.map((m) => m ?? '?')
  // Don't hide a single model behind "+1 more": show it instead.
  const cut = names.length <= max + 1 ? names.length : max
  return { shown: names.slice(0, cut), rest: names.slice(cut) }
}

/** Budget use as a percentage, capped for display: "41%", "0.4%", ">999%". */
export function used(fraction: string | number | null | undefined): string {
  return Number(fraction ?? 0) > 9.99 ? '>999%' : percent(fraction)
}
