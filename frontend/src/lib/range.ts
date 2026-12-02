// Date ranges for the API: "last N days" = from midnight N-1 days ago (in the tracker's zone) up to now.

export const RANGE_CHOICES = [7, 14, 30] as const
export type RangeDays = (typeof RANGE_CHOICES)[number]

/** Today's calendar date in a time zone, as YYYY-MM-DD. */
export function todayIn(tz: string, now: Date = new Date()): string {
  return new Intl.DateTimeFormat('en-CA', { timeZone: tz, year: 'numeric', month: '2-digit', day: '2-digit' }).format(now)
}

/** The `from` date for "last N days": a plain date, which the API reads as midnight in TRACKER_TIMEZONE. */
export function fromDate(days: number, tz: string, now: Date = new Date()): string {
  const [y, m, d] = todayIn(tz, now).split('-').map(Number)
  const start = new Date(Date.UTC(y, m - 1, d - (days - 1)))
  return start.toISOString().slice(0, 10)
}

export function parseDays(value: unknown, fallback: RangeDays = 14): RangeDays {
  const n = Number(value)
  return (RANGE_CHOICES as readonly number[]).includes(n) ? (n as RangeDays) : fallback
}
