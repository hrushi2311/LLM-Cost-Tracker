<script setup lang="ts">
import { computed, nextTick, onMounted, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { api, query } from '../api/client'
import type { AgentView, Agents, BudgetView } from '../api/types'
import AgentName from '../components/AgentName.vue'
import BudgetMeter from '../components/BudgetMeter.vue'
import RangePicker from '../components/RangePicker.vue'
import { SOURCE_LABELS, agentLabel, compact, modelSummary, count, dateRange, dateTime, limit, money, percent } from '../lib/format'
import { fromDate, parseDays, type RangeDays } from '../lib/range'
import { colorOf, loadAgents, state } from '../state'

const route = useRoute()
const router = useRouter()
const days = ref<RangeDays>(parseDays(route.query.days))
const tz = computed(() => state.status?.timezone ?? 'UTC')
const data = ref<Agents | null>(null)
const search = ref('')
const error = ref('')

const selectedId = computed(() => (route.params.agentId as string) || null)
const selected = computed(() => data.value?.agents.find((a) => a.id === selectedId.value) ?? null)

async function load() {
  if (!state.projectId) return
  error.value = ''
  try {
    data.value = await api.get<Agents>(`/api/projects/${state.projectId}/agents${query({ from: fromDate(days.value, tz.value) })}`)
    if (!selectedId.value && data.value.agents.length) {
      await router.replace({ name: 'agents', params: { agentId: data.value.agents[0].id }, query: route.query })
    }
  } catch (e) {
    error.value = (e as Error).message
  }
}

watch(days, (d) => {
  void router.replace({ query: { ...route.query, days: String(d) } })
  void load()
})

const rows = computed(() => {
  const q = search.value.trim().toLowerCase()
  const list = data.value?.agents ?? []
  return q ? list.filter((a) => (a.name + ' ' + (a.displayName ?? '')).toLowerCase().includes(q)) : list
})

function monthly(a: AgentView): BudgetView | null {
  return a.budgets.find((b) => b.period === 'month') ?? a.budgets[0] ?? null
}

function select(a: AgentView) {
  void router.replace({ name: 'agents', params: { agentId: a.id }, query: { days: String(days.value) } })
}

function matchRule(a: AgentView): string {
  switch (a.source) {
    case 'path': return `/proxy/{openai,anthropic}/agent/${a.name}`
    case 'header': return `X-Tracker-Agent: ${a.name}`
    case 'fingerprint': return 'Same system prompt (SHA-256 fingerprint)'
    default: return 'No agent header, path or system prompt'
  }
}

// --- rename --------------------------------------------------------------------------------------------------------
const renameDialog = ref<HTMLDialogElement | null>(null)
const renameValue = ref('')
const renameError = ref('')
function openRename() {
  if (!selected.value) return
  renameValue.value = selected.value.displayName ?? ''
  renameError.value = ''
  renameDialog.value?.showModal()
}
async function saveRename() {
  if (!selected.value) return
  try {
    await api.patch(`/api/agents/${selected.value.id}`, { displayName: renameValue.value.trim() || null })
    renameDialog.value?.close()
    await Promise.all([load(), loadAgents()])
  } catch (e) {
    renameError.value = (e as Error).message
  }
}

// --- merge ---------------------------------------------------------------------------------------------------------
const mergeDialog = ref<HTMLDialogElement | null>(null)
const mergeInto = ref('')
const mergeError = ref('')
const mergeTargets = computed(() => (data.value?.agents ?? []).filter((a) => a.id !== selectedId.value))
function openMerge() {
  mergeInto.value = mergeTargets.value[0]?.id ?? ''
  mergeError.value = ''
  mergeDialog.value?.showModal()
}
async function saveMerge() {
  if (!selected.value || !mergeInto.value) return
  try {
    await api.post(`/api/agents/${selected.value.id}/merge`, { intoAgentId: mergeInto.value })
    mergeDialog.value?.close()
    const into = mergeInto.value
    await Promise.all([load(), loadAgents()])
    await router.replace({ name: 'agents', params: { agentId: into }, query: route.query })
  } catch (e) {
    mergeError.value = (e as Error).message
  }
}

// --- budget --------------------------------------------------------------------------------------------------------
const budgetDialog = ref<HTMLDialogElement | null>(null)
const budgetLimit = ref('')
const budgetAlert = ref(80)
const budgetError = ref('')
function openBudget() {
  const b = selected.value ? monthly(selected.value) : null
  budgetLimit.value = b ? b.limitUsd : ''
  budgetAlert.value = b ? b.alertPct : 80
  budgetError.value = ''
  budgetDialog.value?.showModal()
}
async function saveBudget() {
  if (!selected.value || !state.projectId) return
  const existing = monthly(selected.value)
  const body = { agentId: selected.value.id, period: existing?.period ?? 'month', limitUsd: budgetLimit.value,
    alertPct: budgetAlert.value, enforce: existing?.enforce ?? false }
  try {
    if (existing) {
      await api.put(`/api/projects/${state.projectId}/budgets/${existing.id}`, body)
    } else {
      await api.post(`/api/projects/${state.projectId}/budgets`, body)
    }
    budgetDialog.value?.close()
    await load()
  } catch (e) {
    budgetError.value = (e as Error).message
  }
}

onMounted(async () => {
  await load()
  if (route.query.rename === '1') {
    await nextTick()
    openRename()
    void router.replace({ query: { ...route.query, rename: undefined } })
  }
})
</script>

<template>
  <div>
    <header class="page-head">
      <div>
        <h1>Agents</h1>
        <p class="sub">Discovered automatically from URL path, header or system-prompt fingerprint. Nothing to register.</p>
      </div>
      <div class="actions">
        <label class="visually-hidden" for="agent-search">Search agents</label>
        <input id="agent-search" v-model="search" type="search" placeholder="Search agents" class="search" />
        <RangePicker v-model="days" />
      </div>
    </header>
    <p v-if="data" class="muted small range">{{ dateRange(data.from, data.to, tz) }}</p>
    <p v-if="error" class="error-banner" role="alert">{{ error }}</p>

    <section class="card flush" aria-label="Agents">
      <div class="table-wrap">
        <table>
          <thead>
            <tr>
              <th>Agent</th><th>Discovered via</th><th>Models</th><th class="r">Requests</th>
              <th class="r">Tokens in / out</th><th class="r">Cost</th><th>Monthly budget</th>
            </tr>
          </thead>
          <tbody>
            <tr v-for="a in rows" :key="a.id" class="clickable" :class="{ selected: a.id === selectedId }"
              :aria-selected="a.id === selectedId" tabindex="0" @click="select(a)" @keydown.enter="select(a)">
              <td><AgentName :id="a.id" :name="a.name" :display-name="a.displayName" /></td>
              <td>
                <span class="chip" :class="{ ok: a.source === 'path', blue: a.source === 'header', warn: a.source === 'fingerprint' }">
                  {{ SOURCE_LABELS[a.source] }}
                </span>
              </td>
              <td class="models small">
                <template v-for="ms in [modelSummary(a.models.map((m) => m.model))]" :key="a.id">
                  <span class="mono">{{ ms.shown.join(', ') || '—' }}</span>
                  <span v-if="ms.rest.length" class="chip more" tabindex="0"
                    :aria-label="`and ${ms.rest.length} more: ${ms.rest.join(', ')}`">
                    +{{ ms.rest.length }} more
                    <span class="more-list mono" role="tooltip">{{ ms.rest.join(', ') }}</span>
                  </span>
                </template>
              </td>
              <td class="r num">{{ count(a.requests) }}</td>
              <td class="r num">{{ compact(a.inputTokens + a.cacheReadTokens + a.cacheWriteTokens) }} / {{ compact(a.outputTokens) }}</td>
              <td class="r num strong">{{ money(a.costUsd) }}</td>
              <td><BudgetMeter :budget="monthly(a)" show-alert /></td>
            </tr>
            <tr v-if="data && rows.length === 0"><td colspan="7" class="muted">No agents match.</td></tr>
          </tbody>
        </table>
      </div>
    </section>

    <section v-if="selected" class="card detail" aria-labelledby="detail-title">
      <div class="detail-head">
        <div>
          <h2 id="detail-title" class="detail-name">
            <span class="dot big" :style="{ background: colorOf(selected.id) }" aria-hidden="true"></span>
            {{ agentLabel(selected) }}
          </h2>
          <p class="muted">
            {{ money(selected.costUsd) }} this period · {{ count(selected.requests) }} requests
            <template v-if="selected.requests"> · {{ money(Number(selected.costUsd) / selected.requests) }} per request</template>
          </p>
        </div>
        <div class="actions">
          <button type="button" @click="openRename">Rename</button>
          <button type="button" :disabled="mergeTargets.length === 0" @click="openMerge">Merge</button>
          <button type="button" @click="openBudget">Set budget</button>
          <RouterLink class="button primary-link" to="/runs">View runs</RouterLink>
        </div>
      </div>

      <div class="grid two">
        <div>
          <h3>Cost by model</h3>
          <ul class="by-model">
            <li v-for="m in selected.models" :key="m.provider + m.model">
              <div class="row"><span class="mono small">{{ m.model ?? '(unknown)' }}</span>
                <span class="num small">{{ money(m.costUsd) }} · {{ percent(m.share, 1) }}</span></div>
              <div class="bar"><span :style="{ width: Number(m.share ?? 0) * 100 + '%', background: colorOf(selected.id) }"></span></div>
            </li>
            <li v-if="selected.models.length === 0" class="muted small">No calls in this range.</li>
          </ul>
        </div>
        <div>
          <h3>How it was identified</h3>
          <dl class="facts">
            <dt>Method</dt><dd>{{ SOURCE_LABELS[selected.source] }}</dd>
            <dt>Match</dt><dd class="mono small">{{ matchRule(selected) }}</dd>
            <dt>Slug</dt><dd class="mono small">{{ selected.name }}</dd>
            <dt>First seen</dt><dd>{{ dateTime(selected.firstSeen, tz) }}</dd>
            <dt>Last call</dt><dd>{{ dateTime(selected.lastSeen, tz) }}</dd>
            <dt>Budget</dt>
            <dd :class="{ warn: monthly(selected)?.thresholdReached }">
              <template v-if="monthly(selected)">
                {{ percent(monthly(selected)!.usedFraction) }} of {{ limit(monthly(selected)!.limitUsd) }} · alert at {{ monthly(selected)!.alertPct }}%
              </template>
              <template v-else>None</template>
            </dd>
          </dl>
        </div>
      </div>
    </section>

    <dialog ref="renameDialog" aria-labelledby="rename-title">
      <form method="dialog" @submit.prevent="saveRename">
        <h2 id="rename-title">Rename agent</h2>
        <p class="muted small">Only the display name changes. The slug <code>{{ selected?.name }}</code> keeps matching
          headers and URL paths.</p>
        <div class="field">
          <label for="rename-input">Display name</label>
          <input id="rename-input" v-model="renameValue" type="text" maxlength="100" placeholder="Leave empty to show the slug" />
          <p v-if="renameError" class="error-text" role="alert">{{ renameError }}</p>
        </div>
        <div class="actions">
          <button type="button" @click="renameDialog?.close()">Cancel</button>
          <button type="submit" class="primary">Save</button>
        </div>
      </form>
    </dialog>

    <dialog ref="mergeDialog" aria-labelledby="merge-title">
      <form method="dialog" @submit.prevent="saveMerge">
        <h2 id="merge-title">Merge {{ selected ? agentLabel(selected) : '' }} into…</h2>
        <p class="muted small">Its calls move to the agent you choose, and future calls that would have matched it go
          there too. It is then deleted. This cannot be undone.</p>
        <div class="field">
          <label for="merge-select">Merge into</label>
          <select id="merge-select" v-model="mergeInto">
            <option v-for="a in mergeTargets" :key="a.id" :value="a.id">{{ agentLabel(a) }}</option>
          </select>
          <p v-if="mergeError" class="error-text" role="alert">{{ mergeError }}</p>
        </div>
        <div class="actions">
          <button type="button" @click="mergeDialog?.close()">Cancel</button>
          <button type="submit" class="primary">Merge</button>
        </div>
      </form>
    </dialog>

    <dialog ref="budgetDialog" aria-labelledby="budget-title">
      <form method="dialog" @submit.prevent="saveBudget">
        <h2 id="budget-title">Monthly budget for {{ selected ? agentLabel(selected) : '' }}</h2>
        <div class="field">
          <label for="budget-limit">Limit (USD per month)</label>
          <input id="budget-limit" v-model="budgetLimit" type="text" inputmode="decimal" placeholder="250.00" required />
        </div>
        <div class="field">
          <label for="budget-alert">Alert at (% of the limit)</label>
          <input id="budget-alert" v-model.number="budgetAlert" type="number" min="1" max="100" required />
          <p v-if="budgetError" class="error-text" role="alert">{{ budgetError }}</p>
        </div>
        <div class="actions">
          <button type="button" @click="budgetDialog?.close()">Cancel</button>
          <button type="submit" class="primary">Save budget</button>
        </div>
      </form>
    </dialog>
  </div>
</template>

<style scoped>
.search { width: 220px; }
.range { margin: -12px 0 12px; }
.flush { padding: 4px 8px; }
.models { white-space: nowrap; }
.more { position: relative; margin-left: 6px; cursor: default; }
.more-list { display: none; position: absolute; z-index: 5; left: 0; top: calc(100% + 6px); background: var(--text); color: #fff;
  padding: 8px 10px; border-radius: 8px; font-size: 12px; white-space: normal; width: max-content; max-width: 320px; }
.more:hover .more-list, .more:focus-visible .more-list { display: block; }
.strong { font-weight: 600; }
.detail { margin-top: 16px; display: grid; gap: 18px; }
.detail-head { display: flex; justify-content: space-between; gap: 16px; flex-wrap: wrap; }
.detail-name { display: flex; align-items: center; gap: 10px; font-size: 20px; margin-bottom: 4px; }
.dot.big { width: 13px; height: 13px; }
.primary-link { background: var(--text); color: #fff; border-color: var(--text); }
h3 { margin-bottom: 10px; }
.by-model { list-style: none; padding: 0; margin: 0; display: grid; gap: 12px; }
.by-model .row { display: flex; justify-content: space-between; gap: 8px; margin-bottom: 5px; }
.facts { display: grid; grid-template-columns: 110px minmax(0, 1fr); gap: 8px 16px; margin: 0; font-size: 14px; }
.facts dt { color: var(--muted); }
.facts dd { margin: 0; overflow-wrap: anywhere; }
.visually-hidden { position: absolute; width: 1px; height: 1px; overflow: hidden; clip: rect(0 0 0 0); }
@media (max-width: 720px) { .search { width: 100%; } }
</style>
