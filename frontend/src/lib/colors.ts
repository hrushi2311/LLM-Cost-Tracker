// One colour per agent, the same on every chart and screen. Assignment depends only on the project's agent list
// (first seen, then name), never on the date range or sort order, so an agent keeps its colour everywhere.
// Unnamed fingerprint agents are grey.

export const PALETTE = [
  '#0f6b57', // green
  '#d97706', // orange
  '#2f5bd3', // blue
  '#8b4fc7', // violet
  '#0e7f8c', // teal
  '#c2417a', // pink
  '#6a8a12', // olive
  '#a0522d', // brown
]
export const GREY = '#9aa0a8'

export interface ColorableAgent {
  id: string
  name: string
  displayName: string | null
  source: string
  firstSeen: string
}

export function isUnnamedFingerprint(a: Pick<ColorableAgent, 'source' | 'displayName'>): boolean {
  return a.source === 'fingerprint' && !a.displayName
}

export function agentColors(agents: ColorableAgent[]): Map<string, string> {
  const ordered = [...agents].sort(
    (a, b) => Date.parse(a.firstSeen) - Date.parse(b.firstSeen) || a.name.localeCompare(b.name),
  )
  const colors = new Map<string, string>()
  let i = 0
  for (const a of ordered) {
    if (isUnnamedFingerprint(a)) {
      colors.set(a.id, GREY)
    } else {
      colors.set(a.id, PALETTE[i % PALETTE.length])
      i++
    }
  }
  return colors
}
