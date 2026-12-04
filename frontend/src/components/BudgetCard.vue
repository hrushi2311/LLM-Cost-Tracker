<script setup lang="ts">
import { computed } from 'vue'
import type { BudgetView } from '../api/types'
import { limit, money, shortDate, used as usedLabel } from '../lib/format'

/** A budget's bar: spent so far, the projection to the end of the period (hatched), and the alert marker. */
const props = defineProps<{ budget: BudgetView; title: string; link?: { to: string; text: string } }>()

const used = computed(() => Math.min(100, Number(props.budget.usedFraction) * 100))
const projected = computed(() => Math.min(100, (Number(props.budget.projectedUsd) / Number(props.budget.limitUsd)) * 100))
const day = (d: string) => shortDate(d + 'T12:00:00Z')
</script>

<template>
  <section class="budget-card" :aria-label="title">
    <div class="head">
      <h2>{{ title }} <span v-if="budget.enforce" class="chip" :class="budget.exceeded ? 'warn' : ''">
        {{ budget.exceeded ? 'Blocking calls' : 'Enforced' }}</span></h2>
      <p class="num">
        <strong>{{ money(budget.spentUsd) }}</strong>
        <span class="muted"> of {{ limit(budget.limitUsd) }} · {{ usedLabel(budget.usedFraction) }}</span>
      </p>
    </div>
    <div class="bar-wrap" role="img"
      :aria-label="`${usedLabel(budget.usedFraction)} used, projected ${money(budget.projectedUsd)} by ${day(budget.periodEnd)}, alert at ${budget.alertPct}%`">
      <span class="projected" :style="{ width: projected + '%' }"></span>
      <span class="used" :style="{ width: used + '%', background: budget.exceeded ? 'var(--bad)' : budget.thresholdReached ? 'var(--warn)' : 'var(--accent)' }"></span>
      <span class="marker" :style="{ left: budget.alertPct + '%' }" :title="`Alert at ${budget.alertPct}%`"></span>
    </div>
    <p class="notes small">
      <span class="muted">Projected by {{ day(budget.periodEnd) }}: <strong class="num">{{ money(budget.projectedUsd) }}</strong></span>
      <span v-if="budget.exceeded" class="bad">Over budget{{ budget.enforce ? ': calls are refused until the period ends' : '' }}</span>
      <span v-else-if="budget.thresholdReached" class="warn">Past the {{ budget.alertPct }}% alert</span>
      <span v-else-if="budget.projectedAlertDate" class="warn">Expected to cross the {{ budget.alertPct }}% alert around {{ day(budget.projectedAlertDate) }}</span>
      <span v-else class="muted">Not expected to reach the {{ budget.alertPct }}% alert this period</span>
      <RouterLink v-if="link" :to="link.to">{{ link.text }}</RouterLink>
    </p>
  </section>
</template>

<style scoped>
.head { display: flex; align-items: baseline; justify-content: space-between; gap: 12px; flex-wrap: wrap; margin-bottom: 12px; }
h2 { display: flex; align-items: center; gap: 8px; }
.bar-wrap { position: relative; height: 12px; border-radius: 99px; background: var(--soft); overflow: hidden; margin: 4px 0 10px; }
.projected { position: absolute; inset: 0 auto 0 0; background: repeating-linear-gradient(135deg, #cfe3da 0 6px, #e6f0eb 6px 12px); }
.used { position: absolute; inset: 0 auto 0 0; border-radius: 99px; }
.marker { position: absolute; top: 0; bottom: 0; width: 2px; background: var(--warn); }
.notes { display: flex; gap: 8px 22px; flex-wrap: wrap; align-items: baseline; }
</style>
