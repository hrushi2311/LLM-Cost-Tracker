<script setup lang="ts">
import { computed } from 'vue'
import { agentLabel } from '../lib/format'
import { colorOf } from '../state'

const props = defineProps<{ id: string | null; name: string | null; displayName?: string | null }>()
const label = computed(() => agentLabel({ name: props.name, displayName: props.displayName ?? null }))
</script>

<template>
  <span class="agent">
    <span class="dot" :style="{ background: colorOf(id) }" aria-hidden="true"></span>
    <span :class="{ mono: label.startsWith('agent·') }">{{ label }}</span>
  </span>
</template>

<style scoped>
.agent { display: inline-flex; align-items: center; gap: 9px; min-width: 0; }
</style>
