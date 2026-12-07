// Shapes returned by the tracker's /api endpoints. Money, shares and rates are decimal strings.

export interface Project {
  id: string
  name: string
  keyMasked: string
  createdAt: string
}

export interface ProjectWithKey {
  id: string
  name: string
  key: string
  keyMasked: string
}

export interface BudgetView {
  id: string
  agentId: string | null
  period: 'day' | 'month'
  limitUsd: string
  alertPct: number
  enforce: boolean
  periodStart: string
  periodEnd: string
  spentUsd: string
  usedFraction: string
  projectedUsd: string
  thresholdReached: boolean
  exceeded: boolean
  projectedAlertDate: string | null
}

export interface Summary {
  projectId: string
  from: string
  to: string
  timezone: string
  costUsd: string
  previousCostUsd: string
  costChange: string | null
  requests: number
  previousRequests: number
  tokens: { input: number; output: number; cacheRead: number; cacheWrite: number; reasoning: number; total: number }
  runs: number
  avgCostPerRunUsd: string | null
  errors: number
  errorRate: string | null
  incomplete: number
  incompleteRate: string | null
  unpricedRequests: number
  activeAgents: number
  budgets: BudgetView[]
}

export interface Series {
  key: string
  label: string
  provider: string | null
  source: string | null
  totalCostUsd: string
  costUsd: string[]
  requests: number[]
}

export interface Timeseries {
  from: string
  to: string
  timezone: string
  groupBy: 'agent' | 'model'
  interval: 'hour' | 'day'
  buckets: string[]
  series: Series[]
}

export interface ModelView {
  provider: string
  model: string | null
  requests: number
  inputTokens: number
  outputTokens: number
  cacheReadTokens: number
  cacheWriteTokens: number
  reasoningTokens: number
  costUsd: string
  share: string | null
  unpriced: boolean
  unpricedRequests: number
}

export interface Models {
  from: string
  to: string
  totalCostUsd: string
  models: ModelView[]
}

export type AgentSource = 'path' | 'header' | 'fingerprint' | 'unattributed'

export interface AgentView {
  id: string
  name: string
  displayName: string | null
  source: AgentSource
  firstSeen: string
  lastSeen: string
  requests: number
  inputTokens: number
  outputTokens: number
  cacheReadTokens: number
  cacheWriteTokens: number
  costUsd: string
  errors: number
  unpricedRequests: number
  models: { provider: string; model: string | null; requests: number; costUsd: string; share: string | null }[]
  budgets: BudgetView[]
}

export interface Agents {
  from: string
  to: string
  agents: AgentView[]
}

export interface AgentName {
  id: string
  name: string | null
  displayName: string | null
}

export interface RunSummary {
  runId: string
  calls: number
  agents: AgentName[]
  costUsd: string
  inputTokens: number
  outputTokens: number
  startedAt: string
  endedAt: string
  durationMs: number
  errors: number
  incomplete: number
}

export interface RunPage {
  from: string
  to: string
  runs: RunSummary[]
  nextCursor: string | null
}

export interface CallView {
  index: number
  id: number
  agentId: string | null
  agentName: string | null
  agentDisplayName: string | null
  provider: string
  endpoint: string
  model: string | null
  inputTokens: number
  outputTokens: number
  cacheReadTokens: number
  cacheWriteTokens: number
  reasoningTokens: number
  costUsd: string
  unpriced: boolean
  streamed: boolean
  incomplete: boolean
  statusCode: number
  latencyMs: number
  startedAt: string
  offsetMs: number
}

export interface RunDetail {
  runId: string
  startedAt: string
  endedAt: string
  durationMs: number
  calls: number
  costUsd: string
  inputTokens: number
  outputTokens: number
  cacheReadTokens: number
  cacheWriteTokens: number
  errors: number
  incomplete: number
  models: string[]
  agents: { id: string; name: string | null; displayName: string | null; calls: number; costUsd: string }[]
  events: CallView[]
  truncated: boolean
}

export interface Status {
  version: string
  lastEventAt: string | null
  eventsDropped: number
  queueDepth: number
  queueCapacity: number
  timezone: string
}

export interface ApiErrorBody {
  error: { code: string; message: string }
}

export interface AlertView {
  id: number
  budgetId: string
  agentId: string | null
  agentName: string | null
  agentDisplayName: string | null
  period: 'day' | 'month'
  periodStart: string
  kind: 'threshold' | 'exceeded'
  spentUsd: string
  limitUsd: string
  alertPct: number
  enforce: boolean
  createdAt: string
}

/** A row of the price table, USD per million tokens (decimal strings). */
export interface PriceView {
  provider: string
  model: string
  effectiveFrom: string
  inputPerMtok: string
  outputPerMtok: string
  cacheReadPerMtok?: string | null
  cacheWritePerMtok?: string | null
  source: 'seed' | 'user'
}

/** A model seen in events with no matching price. firstSeen is the UTC date of its oldest unpriced event. */
export interface UnpricedModel {
  provider: string
  model: string
  events: number
  firstSeen: string
  lastSeen: string
}

export interface Prices {
  prices: PriceView[]
  unpriced: UnpricedModel[]
}

export interface RecomputeProgress {
  state: 'idle' | 'running' | 'done' | 'failed'
  all: boolean
  total: number
  examined: number
  updated: number
  stillUnpriced: number
  startedAt?: string | null
  finishedAt?: string | null
  error?: string | null
}
