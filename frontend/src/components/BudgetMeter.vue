<script setup lang="ts">
import { computed } from 'vue'
import type { BudgetView } from '../api/types'
import { limit, used as usedLabel } from '../lib/format'

const props = defineProps<{ budget: BudgetView | null | undefined; showAlert?: boolean }>()

const used = computed(() => Number(props.budget?.usedFraction ?? 0))
const hot = computed(() => props.budget != null && (props.budget.thresholdReached || used.value >= props.budget.alertPct / 100 - 0.05))
</script>

<template>
  <div class="meter">
    <template v-if="budget">
      <div class="bar" :aria-label="`${usedLabel(budget.usedFraction)} of ${limit(budget.limitUsd)} budget used`">
        <span :style="{ width: Math.min(100, used * 100) + '%', background: hot ? 'var(--warn)' : 'var(--text)' }"></span>
      </div>
      <p class="small" :class="hot ? 'warn' : 'muted'">
        {{ usedLabel(budget.usedFraction) }} of {{ limit(budget.limitUsd) }}<template v-if="showAlert"> · alert at {{ budget.alertPct }}%</template>
      </p>
    </template>
    <template v-else>
      <div class="bar"></div>
      <p class="small muted">No budget set</p>
    </template>
  </div>
</template>

<style scoped>
.meter { display: grid; gap: 5px; min-width: 150px; }
</style>
