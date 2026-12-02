<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { api, query } from '../api/client'
import type { RunDetail, RunPage, RunSummary, Summary } from '../api/types'
import AgentName from '../components/AgentName.vue'
import { agentLabel, compact, count, dateTime, duration, money } from '../lib/format'
import { fromDate } from '../lib/range'
import { colorOf, state } from '../state'

const route = useRoute()
const router = useRouter()
const tz = computed(() => state.status?.timezone ?? 'UTC')
const from = computed(() => fromDate(30, tz.value))

const runs = ref<RunSummary[]>([])
const cursor = ref<string | null>(null)
const loadingMore = ref(false)
const detail = ref<RunDetail | null>(null)
const projectAvg = ref<string | null>(null)
const error = ref('')
const listLoaded = ref(false)

const selectedId = computed(() => (route.params.runId as string) || null)

async function loadPage(next?: string | null) {
  if (!state.projectId) return
  loadingMore.value = true
  try {
    const page = await api.get<RunPage>(`/api/projects/${state.projectId}/runs${query({ from: from.value, cursor: next })}`)
    runs.value = next ? [...runs.value, ...page.runs] : page.runs
    cursor.value = page.nextCursor
    listLoaded.value = true
    if (!selectedId.value && runs.value.length) {
      await router.replace({ name: 'runs', params: { runId: runs.value[0].runId } })
    }
  } catch (e) {
    error.value = (e as Error).message
  } finally {
    loadingMore.value = false
  }
}

async function loadDetail(id: string | null) {
  detail.value = null
  if (!id || !state.projectId) return
  try {
    detail.value = await api.get<RunDetail>(`/api/projects/${state.projectId}/runs/${encodeURIComponent(id)}`)
  } catch (e) {
    error.value = (e as Error).message
  }
}

watch(selectedId, loadDetail, { immediate: true })
void loadPage()
void (async () => {
  if (!state.projectId) return
  const s = await api.get<Summary>(`/api/projects/${state.projectId}/summary${query({ from: from.value })}`)
  projectAvg.value = s.avgCostPerRunUsd
})()

const status = computed(() => {
  const d = detail.value
  if (!d) return null
  if (d.errors > 0) return { text: `${d.errors} error${d.errors === 1 ? '' : 's'}`, cls: 'warn' }
  if (d.incomplete > 0) return { text: `${d.incomplete} incomplete`, cls: 'warn' }
  return { text: 'Completed', cls: 'ok' }
})

const slowest = computed(() => {
  const d = detail.value
  if (!d || d.events.length === 0) return null
  return d.events.reduce((a, b) => (b.latencyMs > a.latencyMs ? b : a))
})

const span = computed(() => Math.max(1, detail.value?.durationMs ?? 1))
const runCost = computed(() => Number(detail.value?.costUsd ?? 0))
</script>

<template>
  <div class="runs-layout">
    <section class="card list" aria-labelledby="recent-title">
      <h2 id="recent-title">Recent runs</h2>
      <p class="muted small">Last 30 days, grouped by <code>X-Tracker-Run-Id</code></p>
      <ul>
        <li v-for="r in runs" :key="r.runId">
          <RouterLink :to="{ name: 'runs', params: { runId: r.runId } }" class="run-link"
            :class="{ active: r.runId === selectedId }" :aria-current="r.runId === selectedId ? 'true' : undefined">
            <span>
              <span class="mono run-id">{{ r.runId }}</span>
              <span class="muted small">{{ r.calls }} calls · {{ duration(r.durationMs) }}</span>
            </span>
            <span class="num">{{ money(r.costUsd) }}</span>
          </RouterLink>
        </li>
      </ul>
      <p v-if="listLoaded && runs.length === 0" class="muted small empty">
        No runs yet. Send the same <code>X-Tracker-Run-Id</code> header on every call of one task to group them.
        <RouterLink to="/connect">How</RouterLink>
      </p>
      <button v-if="cursor" type="button" class="more" :disabled="loadingMore" @click="loadPage(cursor)">
        {{ loadingMore ? 'Loading…' : 'Load older runs' }}
      </button>
    </section>

    <div class="run-main">
      <p v-if="error" class="error-banner" role="alert">{{ error }}</p>
      <template v-if="detail">
        <header class="page-head">
          <div>
            <h1>Run <span class="mono">{{ detail.runId }}</span></h1>
            <p class="sub">{{ dateTime(detail.startedAt, tz) }} · grouped by the <code>X-Tracker-Run-Id</code> header</p>
          </div>
          <span v-if="status" class="chip" :class="status.cls">
            <span class="live-dot" :class="{ down: status.cls !== 'ok' }" aria-hidden="true"></span>{{ status.text }}
          </span>
        </header>

        <section class="grid kpis" aria-label="Run figures">
          <div class="card kpi">
            <p class="label">Run cost</p>
            <p class="value">{{ money(detail.costUsd) }}</p>
            <p class="note">vs {{ money(projectAvg) }} project average</p>
          </div>
          <div class="card kpi">
            <p class="label">Tokens</p>
            <p class="value">{{ count(detail.inputTokens + detail.cacheReadTokens + detail.cacheWriteTokens + detail.outputTokens) }}</p>
            <p class="note">{{ count(detail.inputTokens + detail.cacheReadTokens + detail.cacheWriteTokens) }} in · {{ count(detail.outputTokens) }} out</p>
          </div>
          <div class="card kpi">
            <p class="label">LLM calls</p>
            <p class="value">{{ detail.calls }}</p>
            <p class="note">{{ detail.agents.length }} agent{{ detail.agents.length === 1 ? '' : 's' }} · {{ detail.models.length }} model{{ detail.models.length === 1 ? '' : 's' }}</p>
          </div>
          <div class="card kpi">
            <p class="label">Duration</p>
            <p class="value">{{ duration(detail.durationMs) }}</p>
            <p v-if="slowest" class="note">slowest: {{ agentLabel({ name: slowest.agentName, displayName: slowest.agentDisplayName }) }}, {{ duration(slowest.latencyMs) }}</p>
          </div>
        </section>

        <section class="card" aria-labelledby="split-title">
          <h2 id="split-title">Cost by agent in this run</h2>
          <div class="split-bar" role="img" :aria-label="detail.agents.map((a) => `${agentLabel(a)} ${money(a.costUsd)}`).join(', ')">
            <span v-for="a in detail.agents" :key="a.id"
              :style="{ flexGrow: runCost > 0 ? Number(a.costUsd) / runCost : 1, background: colorOf(a.id) }"></span>
          </div>
          <ul class="split-legend">
            <li v-for="a in detail.agents" :key="a.id">
              <AgentName :id="a.id" :name="a.name" :display-name="a.displayName" />
              <span class="num">{{ money(a.costUsd) }}</span>
            </li>
          </ul>
        </section>

        <section class="card flush" aria-labelledby="calls-title">
          <div class="card-head pad">
            <h2 id="calls-title">Calls</h2>
            <span class="muted small">0 s → {{ duration(detail.durationMs) }}</span>
          </div>
          <div class="table-wrap">
            <table>
              <thead>
                <tr><th>#</th><th>Agent</th><th>Model</th><th class="r">In</th><th class="r">Out</th><th class="r">Cost</th><th class="timeline-h">Timeline</th></tr>
              </thead>
              <tbody>
                <tr v-for="e in detail.events" :key="e.id">
                  <td class="muted num">{{ e.index }}</td>
                  <td><AgentName :id="e.agentId" :name="e.agentName" :display-name="e.agentDisplayName" /></td>
                  <td class="mono small">
                    {{ e.model ?? '(unknown)' }}
                    <span v-if="e.statusCode >= 400" class="chip warn">{{ e.statusCode }}</span>
                    <span v-else-if="e.incomplete" class="chip warn">incomplete</span>
                  </td>
                  <td class="r num">{{ compact(e.inputTokens + e.cacheReadTokens + e.cacheWriteTokens) }}</td>
                  <td class="r num">{{ compact(e.outputTokens) }}</td>
                  <td class="r num">{{ e.unpriced ? '—' : money(e.costUsd) }}</td>
                  <td class="timeline">
                    <div class="track" :aria-label="`starts at ${duration(e.offsetMs)}, takes ${duration(e.latencyMs)}`">
                      <span :style="{ left: (e.offsetMs / span) * 100 + '%', width: Math.max(1.5, (e.latencyMs / span) * 100) + '%', background: colorOf(e.agentId) }"></span>
                    </div>
                    <span class="muted small num">{{ duration(e.latencyMs) }}</span>
                  </td>
                </tr>
              </tbody>
            </table>
          </div>
          <p v-if="detail.truncated" class="muted small pad">Showing the first 2,000 calls.</p>
          <p class="privacy small muted pad">
            <span aria-hidden="true">🔒</span> Privacy mode: prompts and responses are not stored. Only model, token
            counts, cost and timing are recorded.
          </p>
        </section>
      </template>
      <p v-else-if="listLoaded && runs.length === 0" class="muted">Nothing to show yet.</p>
    </div>
  </div>
</template>

<style scoped>
.runs-layout { display: grid; grid-template-columns: 260px minmax(0, 1fr); gap: 20px; align-items: start; }
.run-main { display: grid; gap: 16px; min-width: 0; }
.run-main .page-head { margin-bottom: 0; }
.list { padding: 18px 12px; position: sticky; top: 20px; max-height: calc(100vh - 40px); overflow-y: auto; }
.list h2, .list > p { padding: 0 8px; }
.list ul { list-style: none; padding: 0; margin: 10px 0 0; display: grid; gap: 2px; }
.run-link { display: flex; justify-content: space-between; gap: 8px; padding: 10px; border-radius: 9px; color: var(--text); text-decoration: none; }
.run-link > span:first-child { display: grid; min-width: 0; }
.run-link:hover { background: #f6f5f1; }
.run-link.active { background: #eceae4; }
.run-id { font-size: 13px; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.more { margin: 10px 8px 0; }
.empty { padding: 10px 8px; }
.split-bar { display: flex; gap: 2px; height: 14px; border-radius: 99px; overflow: hidden; margin: 14px 0 10px; }
.split-bar span { flex-basis: 0; min-width: 3px; }
.split-legend { list-style: none; margin: 0; padding: 0; display: flex; gap: 8px 22px; flex-wrap: wrap; font-size: 14px; }
.split-legend li { display: inline-flex; gap: 8px; align-items: center; }
.flush { padding: 4px 0 8px; }
.pad { padding: 14px 20px 0; }
.timeline-h { min-width: 220px; }
.timeline { display: grid; grid-template-columns: minmax(140px, 1fr) 52px; gap: 10px; align-items: center; min-width: 220px; }
.track { position: relative; height: 12px; background: #f1f0ec; border-radius: 99px; }
.track span { position: absolute; top: 0; bottom: 0; border-radius: 99px; }
.privacy { border-top: 1px solid var(--line); padding-top: 12px; margin-top: 4px; }
@media (max-width: 1000px) {
  .runs-layout { grid-template-columns: minmax(0, 1fr); }
  .list { position: static; max-height: 360px; }
}
</style>
