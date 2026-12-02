<script setup lang="ts">
import { onMounted, ref } from 'vue'
import { api, query } from '../api/client'
import type { Summary } from '../api/types'
import ConnectSteps from '../components/ConnectSteps.vue'
import { ago, count } from '../lib/format'
import { state } from '../state'

const summary = ref<Summary | null>(null)

onMounted(async () => {
  if (!state.projectId) return
  // "So far": the longest range the API allows.
  const from = new Date(Date.now() - 399 * 86_400_000).toISOString()
  summary.value = await api.get<Summary>(`/api/projects/${state.projectId}/summary${query({ from })}`)
})
</script>

<template>
  <div>
    <header class="page-head">
      <div>
        <h1>Connect your app</h1>
        <p class="sub">
          Change the base URL your LLM client uses. Your provider API key stays in your app and is passed straight
          through, never stored.
        </p>
      </div>
    </header>

    <p v-if="summary && summary.requests > 0" class="live ok" role="status">
      <span class="live-dot" aria-hidden="true"></span>
      <strong>Receiving data.</strong>
      {{ count(summary.requests) }} requests from {{ summary.activeAgents }} agent{{ summary.activeAgents === 1 ? '' : 's' }}
      so far · last event {{ ago(state.status?.lastEventAt) }}.
    </p>
    <p v-else-if="summary" class="live waiting" role="status">
      <span class="live-dot down" aria-hidden="true"></span>
      <strong>Waiting for the first call.</strong> Follow the steps below; this updates every 10 seconds.
    </p>

    <ConnectSteps />
  </div>
</template>

<style scoped>
.live { display: flex; align-items: center; gap: 10px; flex-wrap: wrap; padding: 14px 18px; border-radius: var(--radius); margin-bottom: 16px; }
.live.ok { background: #e2efe8; color: #0b4f3f; }
.live.waiting { background: var(--warn-soft); color: #7a2d06; }
</style>
