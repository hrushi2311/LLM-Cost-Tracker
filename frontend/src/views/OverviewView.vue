<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { api, query } from '../api/client'
import type { Agents, BudgetView, Models, Summary, Timeseries } from '../api/types'
import AgentName from '../components/AgentName.vue'
import BudgetMeter from '../components/BudgetMeter.vue'
import ConnectSteps from '../components/ConnectSteps.vue'
import CostChart from '../components/CostChart.vue'
import RangePicker from '../components/RangePicker.vue'
import {
  SOURCE_LABELS, agentLabel, change, compact, count, dateRange, limit, money, percent, providerLabel, shortDate,
} from '../lib/format'
import { fromDate, parseDays, type RangeDays } from '../lib/range'
import { colorOf, project, state } from '../state'

const route = useRoute()
const router = useRouter()
const days = ref<RangeDays>(parseDays(route.query.days))
const tz = computed(() => state.status?.timezone ?? 'UTC')

const summary = ref<Summary | null>(null)
const series = ref<Timeseries | null>(null)
const models = ref<Models | null>(null)
const agents = ref<Agents | null>(null)
const error = ref('')
const loading = ref(true)

const from = computed(() => fromDate(days.value, tz.value))
const csvHref = computed(() =>
  state.projectId ? `/api/projects/${state.projectId}/events.csv${query({ from: from.value })}` : '#',
)

async function load() {
  if (!state.projectId) return
  loading.value = true
  error.value = ''
  const base = `/api/projects/${state.projectId}`
  const q = query({ from: from.value })
  try {
    const [s, t, m, a] = await Promise.all([
      api.get<Summary>(`${base}/summary${q}`),
      api.get<Timeseries>(`${base}/timeseries${query({ from: from.value, groupBy: 'agent', interval: 'day' })}`),
      api.get<Models>(`${base}/models${q}`),
      api.get<Agents>(`${base}/agents${q}`),
    ])
    summary.value = s
    series.value = t
    models.value = m
    agents.value = a
  } catch (e) {
    error.value = (e as Error).message
  } finally {
    loading.value = false
  }
}

watch(days, (d) => {
  void router.replace({ query: { ...route.query, days: String(d) } })
  void load()
})
void load()

/** A project that has never recorded a call gets the Connect steps instead of empty charts. */
const empty = computed(() => summary.value !== null && summary.value.requests === 0 && !state.status?.lastEventAt)

const inputTotal = computed(() => {
  const t = summary.value?.tokens
  return t ? t.input + t.cacheRead + t.cacheWrite : 0
})

const chartLabels = computed(() => {
  const buckets = series.value?.buckets ?? []
  let lastMonth = ''
  return buckets.map((b) => {
    const label = shortDate(b, tz.value) // "Nov 1"
    const [month, day] = label.split(' ')
    if (month !== lastMonth) {
      lastMonth = month
      return label
    }
    return day
  })
})

const chartSeries = computed(() =>
  (series.value?.series ?? []).map((s) => {
    const agent = state.agents.find((a) => a.id === s.key)
    return {
      key: s.key,
      label: agent ? agentLabel(agent) : s.label,
      color: colorOf(s.key),
      values: s.costUsd.map(Number),
      total: s.totalCostUsd,
    }
  }),
)

function monthlyFirst(budgets: BudgetView[] | undefined): BudgetView | null {
  if (!budgets?.length) return null
  return budgets.find((b) => b.period === 'month') ?? budgets[0]
}

const projectBudget = computed(() => monthlyFirst(summary.value?.budgets))
const budgetTitle = computed(() => {
  const b = projectBudget.value
  if (!b) return ''
  if (b.period === 'day') return "Today's budget"
  const month = new Intl.DateTimeFormat('en-US', { month: 'long', timeZone: 'UTC' }).format(new Date(b.periodStart + 'T00:00:00Z'))
  return `${month} budget`
})
const projectedWidth = computed(() => {
  const b = projectBudget.value
  return b ? Math.min(100, (Number(b.projectedUsd) / Number(b.limitUsd)) * 100) : 0
})
const usedWidth = computed(() => Math.min(100, Number(projectBudget.value?.usedFraction ?? 0) * 100))

/** Fingerprint agents nobody has named yet that first appeared in this range. */
const newAgents = computed(() =>
  state.agents.filter(
    (a) => a.source === 'fingerprint' && !a.displayName && summary.value && a.firstSeen >= summary.value.from,
  ),
)

const topAgents = computed(() =>
  (agents.value?.agents ?? []).filter((a) => a.requests > 0).slice(0, 5),
)
</script>

<template>
  <div>
    <header class="page-head">
      <div>
        <div class="title"><h1>Overview</h1></div>
        <p class="sub">
          {{ project?.name }}<template v-if="summary"> · {{ dateRange(summary.from, summary.to, tz) }}</template> · all providers
        </p>
      </div>
      <div class="actions">
        <RangePicker v-model="days" />
        <a class="button" :href="csvHref" download>Export CSV</a>
      </div>
    </header>

    <p v-if="error" class="error-banner" role="alert">{{ error }}</p>

    <section v-if="empty" class="stack" aria-labelledby="empty-title">
      <div class="card empty-intro">
        <h2 id="empty-title">No calls recorded yet</h2>
        <p class="muted">Point an app at the tracker and its costs appear here within seconds.</p>
      </div>
      <ConnectSteps />
    </section>

    <div v-else-if="summary" class="stack" :aria-busy="loading">
      <section class="grid kpis" aria-label="Key figures">
        <div class="card kpi">
          <p class="label">Total cost</p>
          <p class="value">{{ money(summary.costUsd) }}</p>
          <p class="note" :class="{ warn: Number(summary.costChange) > 0 }">
            <template v-if="summary.costChange !== null">
              <span aria-hidden="true">{{ Number(summary.costChange) > 0 ? '▲' : '▼' }}</span>
              {{ change(summary.costChange) }} vs previous {{ days }} days
            </template>
            <template v-else>No cost in the previous {{ days }} days</template>
          </p>
          <p v-if="summary.unpricedRequests" class="note warn">{{ count(summary.unpricedRequests) }} calls unpriced</p>
        </div>
        <div class="card kpi">
          <p class="label">Tokens</p>
          <p class="value">{{ compact(summary.tokens.total) }}</p>
          <p class="note">{{ compact(inputTotal) }} input · {{ compact(summary.tokens.output) }} output</p>
        </div>
        <div class="card kpi">
          <p class="label">Requests</p>
          <p class="value">{{ count(summary.requests) }}</p>
          <p class="note">across {{ count(summary.runs) }} runs</p>
          <div class="split" aria-label="Errors and incomplete calls">
            <div>
              <p class="k">Errors</p>
              <p class="v" :class="{ bad: summary.errors > 0 }">{{ percent(summary.errorRate) }} <span class="muted small">({{ count(summary.errors) }})</span></p>
            </div>
            <div>
              <p class="k">Incomplete</p>
              <p class="v" :class="{ warn: summary.incomplete > 0 }">{{ percent(summary.incompleteRate) }} <span class="muted small">({{ count(summary.incomplete) }})</span></p>
            </div>
          </div>
        </div>
        <div class="card kpi">
          <p class="label">Avg cost per run</p>
          <p class="value">{{ money(summary.avgCostPerRunUsd) }}</p>
          <p class="note">{{ summary.activeAgents }} agent{{ summary.activeAgents === 1 ? '' : 's' }} active</p>
        </div>
      </section>

      <section v-if="projectBudget" class="card budget" aria-labelledby="budget-title">
        <div class="card-head">
          <h2 id="budget-title">{{ budgetTitle }}</h2>
          <p class="num"><strong>{{ money(projectBudget.spentUsd) }}</strong> <span class="muted">of {{ limit(projectBudget.limitUsd) }} · {{ percent(projectBudget.usedFraction) }}</span></p>
        </div>
        <div class="budget-bar" role="img"
          :aria-label="`${percent(projectBudget.usedFraction)} used, projected ${money(projectBudget.projectedUsd)}, alert at ${projectBudget.alertPct}%`">
          <span class="projected" :style="{ width: projectedWidth + '%' }"></span>
          <span class="used" :style="{ width: usedWidth + '%', background: projectBudget.thresholdReached ? 'var(--warn)' : 'var(--accent)' }"></span>
          <span class="marker" :style="{ left: projectBudget.alertPct + '%' }"></span>
        </div>
        <p class="budget-notes small">
          <span class="muted">Projected by {{ shortDate(projectBudget.periodEnd + 'T12:00:00Z') }}: <strong class="num">{{ money(projectBudget.projectedUsd) }}</strong></span>
          <span v-if="projectBudget.exceeded" class="bad">Over budget</span>
          <span v-else-if="projectBudget.thresholdReached" class="warn">Past the {{ projectBudget.alertPct }}% alert</span>
          <span v-else-if="projectBudget.projectedAlertDate" class="warn">Crosses the {{ projectBudget.alertPct }}% alert around {{ shortDate(projectBudget.projectedAlertDate + 'T12:00:00Z') }}</span>
          <span v-else class="muted">Not expected to reach the {{ projectBudget.alertPct }}% alert this period</span>
          <RouterLink to="/agents">See which agent is driving it</RouterLink>
        </p>
      </section>

      <section class="card" aria-labelledby="chart-title">
        <div class="card-head">
          <h2 id="chart-title">Daily cost by agent</h2>
          <ul class="legend">
            <li v-for="s in chartSeries" :key="s.key">
              <span class="dot" :style="{ background: s.color }" aria-hidden="true"></span>
              <span :class="{ mono: s.label.startsWith('agent·') }">{{ s.label }}</span>
              <span class="muted num">{{ money(s.total) }}</span>
            </li>
          </ul>
        </div>
        <CostChart :labels="chartLabels" :series="chartSeries" title="Daily cost stacked by agent" />
        <p v-for="a in newAgents" :key="a.id" class="new-agent small">
          <span aria-hidden="true">ⓘ</span>
          New agent auto-detected on {{ shortDate(a.firstSeen, tz) }} by system-prompt fingerprint:
          <code>{{ agentLabel(a) }}</code>
          <RouterLink :to="{ name: 'agents', params: { agentId: a.id }, query: { rename: '1' } }">Name it</RouterLink>
        </p>
      </section>

      <div class="grid two">
        <section class="card" aria-labelledby="models-title">
          <div class="card-head"><h2 id="models-title">Cost by model</h2></div>
          <div class="table-wrap">
            <table>
              <thead>
                <tr><th>Model</th><th class="r">Requests</th><th class="r">Cost</th><th>Share</th></tr>
              </thead>
              <tbody>
                <tr v-for="m in models?.models ?? []" :key="m.provider + '/' + m.model">
                  <td>
                    <span class="mono">{{ m.model ?? '(unknown)' }}</span>
                    <span v-if="m.unpriced" class="chip warn" title="No price for this model yet">unpriced</span>
                    <p class="muted small">{{ providerLabel(m.provider) }}</p>
                  </td>
                  <td class="r num">{{ count(m.requests) }}</td>
                  <td class="r num">{{ money(m.costUsd) }}</td>
                  <td>
                    <div class="share">
                      <div class="bar"><span :style="{ width: Number(m.share ?? 0) * 100 + '%' }"></span></div>
                      <span class="muted small num">{{ percent(m.share, 1) }}</span>
                    </div>
                  </td>
                </tr>
              </tbody>
            </table>
          </div>
        </section>

        <section class="card" aria-labelledby="agents-title">
          <div class="card-head">
            <h2 id="agents-title">Agents</h2>
            <RouterLink to="/agents">View all</RouterLink>
          </div>
          <ul class="agent-list">
            <li v-for="a in topAgents" :key="a.id">
              <div>
                <AgentName :id="a.id" :name="a.name" :display-name="a.displayName" />
                <p class="muted small via">via {{ a.source === 'path' ? 'URL path' : SOURCE_LABELS[a.source].toLowerCase() }}</p>
              </div>
              <span class="num cost">{{ money(a.costUsd) }}</span>
              <BudgetMeter :budget="monthlyFirst(a.budgets)" />
            </li>
          </ul>
        </section>
      </div>
    </div>
  </div>
</template>

<style scoped>
.empty-intro { display: grid; gap: 6px; }
.budget-bar { position: relative; height: 12px; border-radius: 99px; background: var(--soft); overflow: hidden; margin: 4px 0 10px; }
.budget-bar .projected { position: absolute; inset: 0 auto 0 0;
  background: repeating-linear-gradient(135deg, #cfe3da 0 6px, #e6f0eb 6px 12px); }
.budget-bar .used { position: absolute; inset: 0 auto 0 0; border-radius: 99px; }
.budget-bar .marker { position: absolute; top: 0; bottom: 0; width: 2px; background: var(--warn); }
.budget-notes { display: flex; gap: 22px; flex-wrap: wrap; align-items: baseline; }
.legend { display: flex; flex-wrap: wrap; gap: 6px 18px; list-style: none; margin: 0; padding: 0; font-size: 13px; }
.legend li { display: inline-flex; align-items: center; gap: 6px; }
.new-agent { margin-top: 14px; background: #f4f3ef; border-radius: 10px; padding: 10px 14px; display: flex; gap: 8px;
  flex-wrap: wrap; align-items: center; }
.share { display: grid; grid-template-columns: minmax(60px, 1fr) auto; gap: 10px; align-items: center; min-width: 120px; }
.agent-list { list-style: none; margin: 0; padding: 0; }
.agent-list li { display: grid; grid-template-columns: minmax(0, 1fr) auto minmax(150px, 190px); gap: 16px; align-items: center;
  padding: 12px 0; border-bottom: 1px solid var(--line); }
.agent-list li:last-child { border-bottom: none; }
.via { margin-left: 19px; }
.cost { font-weight: 500; }
@media (max-width: 520px) {
  .agent-list li { grid-template-columns: minmax(0, 1fr) auto; }
  .agent-list li > :last-child { grid-column: 1 / -1; }
}
</style>
