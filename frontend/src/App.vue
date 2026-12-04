<script setup lang="ts">
import { onBeforeUnmount, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import AlertBanner from './components/AlertBanner.vue'
import SideBar from './components/SideBar.vue'
import { loadProjects, pollStatus, state } from './state'

const route = useRoute()
const router = useRouter()
const ready = ref(false)
const loadError = ref('')
let timer: number | undefined

// Once signed in: load projects, then poll /api/status every 10 s for the live indicator (no websockets in v0.1).
watch(
  () => state.signedIn,
  async (signedIn) => {
    window.clearInterval(timer)
    ready.value = false
    if (!signedIn) return
    try {
      await loadProjects()
      if (state.projects.length === 0 && route.name !== 'new-project') {
        await router.replace({ name: 'new-project' })
      }
      ready.value = true
      timer = window.setInterval(pollStatus, 10_000)
    } catch (e) {
      loadError.value = (e as Error).message
    }
  },
  { immediate: true },
)

onBeforeUnmount(() => window.clearInterval(timer))
</script>

<template>
  <div v-if="route.meta.public" class="public">
    <RouterView />
  </div>
  <div v-else class="layout">
    <a class="skip" href="#main">Skip to content</a>
    <SideBar />
    <main id="main" class="content" tabindex="-1">
      <p v-if="loadError" class="error-banner" role="alert">Could not load projects: {{ loadError }}</p>
      <template v-else-if="ready">
        <AlertBanner />
        <RouterView :key="`${state.projectId}`" />
      </template>
      <p v-else class="muted loading">Loading…</p>
    </main>
  </div>
</template>
