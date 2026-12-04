<script setup lang="ts">
import { computed, ref } from 'vue'
import type { AlertView } from '../api/types'
import { agentLabel, limit, money, shortDate } from '../lib/format'
import { isCurrentPeriod } from '../lib/range'
import { state } from '../state'

const DISMISSED = 'llmct.dismissedAlerts'
const dismissed = ref<Set<number>>(new Set(JSON.parse(sessionStorage.getItem(DISMISSED) ?? '[]')))

/** One line per budget: its latest alert in the running period (exceeded wins over threshold). */
const shown = computed(() => {
  const tz = state.status?.timezone ?? 'UTC'
  const latest = new Map<string, AlertView>()
  for (const a of state.alerts) {
    if (!isCurrentPeriod(a.period, a.periodStart, tz) || dismissed.value.has(a.id)) continue
    const prev = latest.get(a.budgetId)
    if (!prev || (a.kind === 'exceeded' && prev.kind !== 'exceeded')) latest.set(a.budgetId, a)
  }
  return [...latest.values()].sort((a, b) => (a.kind === b.kind ? 0 : a.kind === 'exceeded' ? -1 : 1))
})

function who(a: AlertView): string {
  return a.agentId ? agentLabel({ name: a.agentName, displayName: a.agentDisplayName }) : 'The project'
}

function dismiss(a: AlertView) {
  dismissed.value = new Set([...dismissed.value, a.id])
  sessionStorage.setItem(DISMISSED, JSON.stringify([...dismissed.value]))
}
</script>

<template>
  <div v-if="shown.length" class="alerts" role="region" aria-label="Budget alerts">
    <p v-for="a in shown" :key="a.id" class="alert" :class="a.kind" role="alert">
      <span class="icon" aria-hidden="true">{{ a.kind === 'exceeded' ? '⛔' : '⚠' }}</span>
      <span>
        <strong>{{ who(a) }}</strong>
        <template v-if="a.kind === 'exceeded'"> exceeded its {{ limit(a.limitUsd) }} {{ a.period === 'day' ? 'daily' : 'monthly' }} budget</template>
        <template v-else> passed {{ a.alertPct }}% of its {{ limit(a.limitUsd) }} {{ a.period === 'day' ? 'daily' : 'monthly' }} budget</template>
        ({{ money(a.spentUsd) }} spent, {{ shortDate(a.createdAt, state.status?.timezone ?? 'UTC') }}).
        <template v-if="a.kind === 'exceeded' && a.enforce"> Calls are being refused with 429 until the period ends.</template>
      </span>
      <RouterLink :to="a.agentId ? { name: 'agents', params: { agentId: a.agentId } } : '/overview'">Details</RouterLink>
      <button type="button" class="link dismiss" :aria-label="`Dismiss alert for ${who(a)}`" @click="dismiss(a)">Dismiss</button>
    </p>
  </div>
</template>

<style scoped>
.alerts { display: grid; gap: 8px; margin-bottom: 18px; }
.alert { display: flex; gap: 10px; align-items: baseline; flex-wrap: wrap; padding: 12px 16px; border-radius: 10px; font-size: 14px; }
.alert.threshold { background: var(--warn-soft); color: #6e2a07; }
.alert.exceeded { background: #fdecea; color: #8a1c13; }
.alert a, .alert .dismiss { color: inherit; }
.dismiss { margin-left: auto; font-size: 13px; }
</style>
