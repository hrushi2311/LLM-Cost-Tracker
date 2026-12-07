<script setup lang="ts">
import { computed, onMounted, onUnmounted, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ApiError, api } from '../api/client'
import type { BudgetView, Prices, PriceView, RecomputeProgress, UnpricedModel } from '../api/types'
import BudgetMeter from '../components/BudgetMeter.vue'
import { agentLabel, count, limit, providerLabel, shortDate } from '../lib/format'
import { BASELINE_DATE, perMtok, priceBody, progressFraction, type PriceForm } from '../lib/prices'
import { loadAgents, pollStatus, state } from '../state'

const route = useRoute()
const router = useRouter()
const day = (d: string) => shortDate(d + 'T12:00:00Z')

// --- prices --------------------------------------------------------------------------------------------------------
const prices = ref<Prices | null>(null)
const error = ref('')
const search = ref('')

async function loadPrices() {
  try {
    prices.value = await api.get<Prices>('/api/prices')
    error.value = ''
  } catch (e) {
    error.value = (e as Error).message
  }
}

const rows = computed<PriceView[]>(() => {
  const q = search.value.trim().toLowerCase()
  const list = prices.value?.prices ?? []
  return q ? list.filter((p) => (p.provider + ' ' + p.model).toLowerCase().includes(q)) : list
})
const unpriced = computed<UnpricedModel[]>(() => prices.value?.unpriced ?? [])
const providers = computed(() => {
  const all = new Set(['openai', 'anthropic'])
  for (const p of prices.value?.prices ?? []) all.add(p.provider)
  for (const u of unpriced.value) all.add(u.provider)
  return [...all]
})

// --- add price -----------------------------------------------------------------------------------------------------
const priceDialog = ref<HTMLDialogElement | null>(null)
const priceError = ref('')
const justAdded = ref<string | null>(null)
const today = () => new Date().toISOString().slice(0, 10)
const form = ref<PriceForm>(blankForm())
function blankForm(over: Partial<PriceForm> = {}): PriceForm {
  return { provider: 'openai', model: '', effectiveFrom: today(), inputPerMtok: '', outputPerMtok: '',
    cacheReadPerMtok: '', cacheWritePerMtok: '', ...over }
}
/** For an unpriced model the date defaults to its first unpriced call, so a recompute covers all of them. */
function openAddPrice(u?: UnpricedModel) {
  form.value = blankForm(u ? { provider: u.provider, model: u.model, effectiveFrom: u.firstSeen } : {})
  priceError.value = ''
  priceDialog.value?.showModal()
}
async function savePrice() {
  const checked = priceBody(form.value)
  if ('error' in checked) {
    priceError.value = checked.error
    return
  }
  try {
    await api.post('/api/prices', checked.body)
    priceDialog.value?.close()
    justAdded.value = checked.body.model
    await loadPrices()
  } catch (e) {
    priceError.value = (e as Error).message
  }
}

// --- recompute -----------------------------------------------------------------------------------------------------
const progress = ref<RecomputeProgress | null>(null)
const recomputeError = ref('')
let timer: number | undefined
const running = computed(() => progress.value?.state === 'running')
const fraction = computed(() => progressFraction(progress.value))

async function pollRecompute() {
  try {
    progress.value = await api.get<RecomputeProgress>('/api/prices/recompute')
  } catch (e) {
    recomputeError.value = (e as Error).message
  }
  if (running.value) {
    timer = window.setTimeout(pollRecompute, 700)
  } else if (progress.value?.state === 'done' && timer !== undefined) {
    timer = undefined
    justAdded.value = null
    await Promise.all([loadPrices(), pollStatus()]) // costs changed: unpriced list, budget banner
  }
}
async function recompute() {
  recomputeError.value = ''
  try {
    progress.value = await api.post<RecomputeProgress>('/api/prices/recompute')
    timer = window.setTimeout(pollRecompute, 300)
  } catch (e) {
    recomputeError.value = e instanceof ApiError && e.status === 409 ? 'A recompute is already running.' : (e as Error).message
    void pollRecompute()
  }
}

// --- budgets -------------------------------------------------------------------------------------------------------
const budgets = ref<BudgetView[]>([])
async function loadBudgets() {
  if (!state.projectId) return
  budgets.value = await api.get<BudgetView[]>(`/api/projects/${state.projectId}/budgets`)
}
function scopeLabel(b: BudgetView): string {
  if (!b.agentId) return 'Whole project'
  const a = state.agents.find((x) => x.id === b.agentId)
  return a ? agentLabel(a) : 'Agent'
}
const budgetDialog = ref<HTMLDialogElement | null>(null)
const editing = ref<BudgetView | null>(null)
const bScope = ref('')
const bPeriod = ref<'day' | 'month'>('month')
const bLimit = ref('')
const bAlert = ref(80)
const bEnforce = ref(false)
const budgetError = ref('')
function openBudget(b?: BudgetView) {
  editing.value = b ?? null
  bScope.value = b?.agentId ?? ''
  bPeriod.value = b?.period ?? 'month'
  bLimit.value = b?.limitUsd ?? ''
  bAlert.value = b?.alertPct ?? 80
  bEnforce.value = b?.enforce ?? false
  budgetError.value = ''
  budgetDialog.value?.showModal()
}
async function saveBudget() {
  if (!state.projectId) return
  const body = { agentId: bScope.value || null, period: bPeriod.value, limitUsd: bLimit.value.trim().replace(/^\$/, ''),
    alertPct: bAlert.value, enforce: bEnforce.value }
  try {
    if (editing.value) {
      await api.put(`/api/projects/${state.projectId}/budgets/${editing.value.id}`, body)
    } else {
      await api.post(`/api/projects/${state.projectId}/budgets`, body)
    }
    budgetDialog.value?.close()
    await Promise.all([loadBudgets(), pollStatus()])
  } catch (e) {
    budgetError.value = (e as Error).message
  }
}
async function deleteBudget(b: BudgetView) {
  if (!state.projectId || !window.confirm(`Delete the ${b.period === 'day' ? 'daily' : 'monthly'} budget for ${scopeLabel(b)}?`)) return
  await api.delete(`/api/projects/${state.projectId}/budgets/${b.id}`)
  await Promise.all([loadBudgets(), pollStatus()])
}

// --- webhook test --------------------------------------------------------------------------------------------------
const testResult = ref<{ ok: boolean; text: string } | null>(null)
const testing = ref(false)
async function sendTest() {
  testing.value = true
  testResult.value = null
  try {
    const r = await api.post<{ delivered: boolean; status?: number | null; error?: string | null }>('/api/alerts/test')
    testResult.value = r.delivered
      ? { ok: true, text: `Delivered${r.status ? ` (HTTP ${r.status})` : ''}. Check your channel for the sample alert.` }
      : { ok: false, text: `Not delivered: ${r.error ?? `HTTP ${r.status}`}.` }
  } catch (e) {
    testResult.value = {
      ok: false,
      text: e instanceof ApiError && e.code === 'webhook_not_configured'
        ? 'No webhook is configured. Set TRACKER_ALERTS_WEBHOOK_URL and restart the tracker. Alerts still show on the dashboard and in the log.'
        : (e as Error).message,
    }
  } finally {
    testing.value = false
  }
}

// --- page ----------------------------------------------------------------------------------------------------------
/** Overview's "unpriced" links arrive as ?add=<provider>/<model>: open the dialog for that model. */
function openFromQuery() {
  const add = typeof route.query.add === 'string' ? route.query.add : ''
  if (!add || !prices.value) return
  const [provider, ...rest] = add.split('/')
  const model = rest.join('/')
  const u = unpriced.value.find((x) => x.provider === provider && x.model === model)
  openAddPrice(u ?? { provider, model, events: 0, firstSeen: today(), lastSeen: '' })
  void router.replace({ query: {} })
}

onMounted(async () => {
  await Promise.all([loadPrices(), loadBudgets(), pollRecompute(), state.agents.length ? null : loadAgents()])
  openFromQuery()
})
onUnmounted(() => window.clearTimeout(timer))
watch(() => state.projectId, () => void loadBudgets())
</script>

<template>
  <div>
    <header class="page-head">
      <div>
        <h1>Settings</h1>
        <p class="sub">Prices used to work out the cost of each call, budgets, and the alert webhook.</p>
      </div>
    </header>

    <p v-if="error" class="error-banner" role="alert">{{ error }}</p>

    <div class="stack">
      <section v-if="unpriced.length" class="card unpriced" aria-labelledby="unpriced-title">
        <div class="card-head">
          <h2 id="unpriced-title">Unpriced models <span class="chip warn">{{ unpriced.length }}</span></h2>
        </div>
        <p class="muted small intro">
          Calls to these models have no matching price, so their cost is not counted yet. Add a price from the date the
          model was first seen, then recompute to fill in the cost of those calls.
        </p>
        <div class="table-wrap">
          <table>
            <thead>
              <tr><th>Model</th><th>Provider</th><th class="r">Unpriced calls</th><th>First seen</th><th>Last seen</th><th></th></tr>
            </thead>
            <tbody>
              <tr v-for="u in unpriced" :key="u.provider + '/' + u.model">
                <td class="mono">{{ u.model }}</td>
                <td>{{ providerLabel(u.provider) }}</td>
                <td class="r num">{{ count(u.events) }}</td>
                <td class="num">{{ day(u.firstSeen) }}</td>
                <td class="num">{{ shortDate(u.lastSeen) }}</td>
                <td class="r">
                  <button type="button" class="primary small-btn" :aria-label="`Add price for ${u.model}`" @click="openAddPrice(u)">Add price</button>
                </td>
              </tr>
            </tbody>
          </table>
        </div>
      </section>

      <section class="card" aria-labelledby="recompute-title">
        <div class="card-head">
          <h2 id="recompute-title">Recompute costs</h2>
          <button type="button" :class="{ primary: !!justAdded || unpriced.length > 0 }" :disabled="running" @click="recompute">
            {{ running ? 'Recomputing…' : 'Recompute unpriced calls' }}
          </button>
        </div>
        <p class="muted small">
          Prices each call that has no cost yet, using the price in effect on the day of the call. Runs in batches of
          5,000 in the background and is safe while your apps keep sending traffic. Calls that already have a cost keep it.
        </p>
        <p v-if="justAdded && !running" class="note warn small" role="status">
          Price for <span class="mono">{{ justAdded }}</span> added. Recompute to apply it to past calls.
        </p>
        <div v-if="progress && progress.state !== 'idle'" class="progress" role="status" aria-live="polite">
          <div class="bar thick" role="progressbar" aria-label="Recompute progress" aria-valuemin="0" aria-valuemax="100"
            :aria-valuenow="Math.round(fraction * 100)">
            <span :style="{ width: fraction * 100 + '%', background: progress.state === 'failed' ? 'var(--bad)' : 'var(--accent)' }"></span>
          </div>
          <p class="small num">
            <template v-if="progress.state === 'running'">
              {{ count(progress.examined) }} of {{ count(progress.total) }} calls checked · {{ count(progress.updated) }} priced
            </template>
            <template v-else-if="progress.state === 'done'">
              Done: {{ count(progress.updated) }} {{ progress.updated === 1 ? 'call' : 'calls' }} priced,
              {{ count(progress.stillUnpriced) }} still unpriced<template v-if="progress.finishedAt"> · {{ shortDate(progress.finishedAt) }}</template>.
            </template>
            <template v-else>
              <span class="bad">{{ progress.error }}</span> ({{ count(progress.examined) }} of {{ count(progress.total) }} checked)
            </template>
          </p>
        </div>
        <p v-if="recomputeError" class="error-text" role="alert">{{ recomputeError }}</p>
      </section>

      <section class="card" aria-labelledby="prices-title">
        <div class="card-head">
          <h2 id="prices-title">Prices <span class="muted small">USD per million tokens</span></h2>
          <div class="actions">
            <input v-model="search" type="search" class="search" placeholder="Filter models" aria-label="Filter prices" />
            <button type="button" @click="openAddPrice()">Add price</button>
          </div>
        </div>
        <div class="table-wrap">
          <table>
            <thead>
              <tr>
                <th>Model</th><th>Provider</th><th>From</th><th class="r">Input</th><th class="r">Output</th>
                <th class="r">Cache read</th><th class="r">Cache write (5 min)</th><th>Source</th>
              </tr>
            </thead>
            <tbody>
              <tr v-for="p in rows" :key="p.provider + '/' + p.model + '/' + p.effectiveFrom">
                <td class="mono">{{ p.model }}</td>
                <td>{{ providerLabel(p.provider) }}</td>
                <td class="num">
                  <span v-if="p.effectiveFrom === BASELINE_DATE" class="muted"
                    title="Seed price: the provider's current price, applied to every earlier call too">Baseline</span>
                  <template v-else>{{ day(p.effectiveFrom) }}</template>
                </td>
                <td class="r num">{{ perMtok(p.inputPerMtok) }}</td>
                <td class="r num">{{ perMtok(p.outputPerMtok) }}</td>
                <td class="r num">{{ perMtok(p.cacheReadPerMtok) || '—' }}</td>
                <td class="r num">{{ perMtok(p.cacheWritePerMtok) || '—' }}</td>
                <td><span class="chip" :class="p.source === 'user' ? 'blue' : ''">{{ p.source === 'user' ? 'Added here' : 'Seed' }}</span></td>
              </tr>
              <tr v-if="prices && !rows.length"><td colspan="8" class="muted">No prices match.</td></tr>
            </tbody>
          </table>
        </div>
        <p class="muted small foot">
          Seed prices come from the providers' official pricing pages (standard tier). Adding a price creates a new row from
          its own date, so costs already worked out never change. A model name with a dated suffix (gpt-4o-2024-08-06,
          claude-haiku-4-5-20251001) uses the price of its base name. "—" in a cache column means the input price is used.
        </p>
      </section>

      <section class="card" aria-labelledby="budgets-title">
        <div class="card-head">
          <h2 id="budgets-title">Budgets</h2>
          <button type="button" @click="openBudget()">Add budget</button>
        </div>
        <div v-if="budgets.length" class="table-wrap">
          <table>
            <thead>
              <tr><th>Applies to</th><th>Period</th><th>Used</th><th>Alert</th><th>Enforced</th><th></th></tr>
            </thead>
            <tbody>
              <tr v-for="b in budgets" :key="b.id">
                <td>{{ scopeLabel(b) }}</td>
                <td>{{ b.period === 'day' ? 'Daily' : 'Monthly' }}</td>
                <td><BudgetMeter :budget="b" /></td>
                <td class="num">{{ b.alertPct }}%</td>
                <td><span v-if="b.enforce" class="chip" :class="b.exceeded ? 'warn' : ''">{{ b.exceeded ? 'Blocking calls' : 'Yes' }}</span><span v-else class="muted">No</span></td>
                <td class="r actions-cell">
                  <button type="button" class="link" @click="openBudget(b)">Edit</button>
                  <button type="button" class="danger-link" @click="deleteBudget(b)">Delete</button>
                </td>
              </tr>
            </tbody>
          </table>
        </div>
        <p v-else class="muted">No budgets yet. Add one for the whole project or for a single agent.</p>
      </section>

      <section class="card" aria-labelledby="webhook-title">
        <div class="card-head">
          <h2 id="webhook-title">Alert webhook</h2>
          <button type="button" :disabled="testing" @click="sendTest">{{ testing ? 'Sending…' : 'Send test alert' }}</button>
        </div>
        <p class="muted small">
          Budget alerts are posted as Slack-compatible JSON to <span class="mono">TRACKER_ALERTS_WEBHOOK_URL</span>. The
          test sends one sample alert, without retries.
        </p>
        <p v-if="testResult" class="small" :class="testResult.ok ? 'ok-text' : 'bad'" role="status">{{ testResult.text }}</p>
      </section>
    </div>

    <dialog ref="priceDialog" aria-labelledby="price-title">
      <form method="dialog" @submit.prevent="savePrice">
        <h2 id="price-title">Add price</h2>
        <p class="muted small">USD per million tokens. A new row: earlier prices and costs stay as they are.</p>
        <div class="row2">
          <div class="field">
            <label for="price-provider">Provider</label>
            <select id="price-provider" v-model="form.provider">
              <option v-for="p in providers" :key="p" :value="p">{{ providerLabel(p) }}</option>
            </select>
          </div>
          <div class="field">
            <label for="price-from">Applies from</label>
            <input id="price-from" v-model="form.effectiveFrom" type="date" required />
          </div>
        </div>
        <div class="field">
          <label for="price-model">Model</label>
          <input id="price-model" v-model="form.model" type="text" class="mono" placeholder="gpt-4o" required autocomplete="off" />
        </div>
        <div class="row2">
          <div class="field">
            <label for="price-input">Input</label>
            <input id="price-input" v-model="form.inputPerMtok" type="text" inputmode="decimal" placeholder="2.50" required />
          </div>
          <div class="field">
            <label for="price-output">Output</label>
            <input id="price-output" v-model="form.outputPerMtok" type="text" inputmode="decimal" placeholder="10.00" required />
          </div>
          <div class="field">
            <label for="price-cache-read">Cache read <span class="muted">(optional)</span></label>
            <input id="price-cache-read" v-model="form.cacheReadPerMtok" type="text" inputmode="decimal" placeholder="= input" />
          </div>
          <div class="field">
            <label for="price-cache-write">Cache write, 5 min <span class="muted">(optional)</span></label>
            <input id="price-cache-write" v-model="form.cacheWritePerMtok" type="text" inputmode="decimal" placeholder="= input" />
          </div>
        </div>
        <p v-if="priceError" class="error-text" role="alert">{{ priceError }}</p>
        <div class="actions">
          <button type="button" @click="priceDialog?.close()">Cancel</button>
          <button type="submit" class="primary">Save price</button>
        </div>
      </form>
    </dialog>

    <dialog ref="budgetDialog" aria-labelledby="sbudget-title">
      <form method="dialog" @submit.prevent="saveBudget">
        <h2 id="sbudget-title">{{ editing ? 'Edit budget' : 'Add budget' }}</h2>
        <div class="row2">
          <div class="field">
            <label for="sbudget-scope">Applies to</label>
            <select id="sbudget-scope" v-model="bScope" :disabled="!!editing">
              <option value="">Whole project</option>
              <option v-for="a in state.agents" :key="a.id" :value="a.id">{{ agentLabel(a) }}</option>
            </select>
          </div>
          <div class="field">
            <label for="sbudget-period">Period</label>
            <select id="sbudget-period" v-model="bPeriod" :disabled="!!editing">
              <option value="month">Monthly</option>
              <option value="day">Daily</option>
            </select>
          </div>
        </div>
        <div class="row2">
          <div class="field">
            <label for="sbudget-limit">Limit (USD)</label>
            <input id="sbudget-limit" v-model="bLimit" type="text" inputmode="decimal" placeholder="250.00" required />
          </div>
          <div class="field">
            <label for="sbudget-alert">Alert at (%)</label>
            <input id="sbudget-alert" v-model.number="bAlert" type="number" min="1" max="100" required />
          </div>
        </div>
        <div class="field check">
          <input id="sbudget-enforce" v-model="bEnforce" type="checkbox" />
          <label for="sbudget-enforce">Block calls once the budget is exceeded
            <span class="muted small">(the proxy answers 429 until the period ends or the limit is raised)</span></label>
        </div>
        <p v-if="editing" class="muted small">Current limit {{ limit(editing.limitUsd) }}. To change who or which period it covers, delete it and add a new one.</p>
        <p v-if="budgetError" class="error-text" role="alert">{{ budgetError }}</p>
        <div class="actions">
          <button type="button" @click="budgetDialog?.close()">Cancel</button>
          <button type="submit" class="primary">Save budget</button>
        </div>
      </form>
    </dialog>
  </div>
</template>

<style scoped>
.unpriced { border-color: var(--warn); background: linear-gradient(var(--warn-soft), var(--warn-soft)) top / 100% 4px no-repeat, var(--card); }
.unpriced h2 { display: flex; align-items: center; gap: 8px; }
.intro { margin-bottom: 10px; }
.small-btn { padding: 5px 11px; font-size: 13px; }
.progress { display: grid; gap: 8px; margin-top: 14px; }
.note { margin-top: 10px; }
.search { width: 200px; }
.foot { margin-top: 12px; }
.row2 { display: grid; grid-template-columns: 1fr 1fr; gap: 0 12px; }
.actions-cell { white-space: nowrap; display: flex; gap: 14px; justify-content: flex-end; }
.ok-text { color: #0b5c49; }
.check { display: flex; gap: 8px; align-items: flex-start; }
.check input { margin-top: 3px; }
h2 .muted { font-weight: 400; margin-left: 6px; }
</style>
