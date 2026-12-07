<script setup lang="ts">
import { computed } from 'vue'
import { useRouter } from 'vue-router'
import { selectProject, signOut, state } from '../state'
import { ago } from '../lib/format'
import NavIcon from './NavIcon.vue'

const router = useRouter()

const links = [
  { to: '/overview', label: 'Overview', icon: 'grid' },
  { to: '/agents', label: 'Agents', icon: 'bot' },
  { to: '/runs', label: 'Runs', icon: 'list' },
  { to: '/connect', label: 'Connect app', icon: 'plug' },
  { to: '/settings', label: 'Settings', icon: 'gear' },
] as const

const statusLine = computed(() => {
  if (state.statusError) return { ok: false, title: 'Tracker unreachable', detail: 'Retrying every 10 s' }
  const s = state.status
  if (!s) return { ok: true, title: 'Checking…', detail: '' }
  const drops = s.eventsDropped > 0 ? ` · ${s.eventsDropped} dropped` : ''
  return { ok: true, title: 'Proxy healthy', detail: `Last event ${ago(s.lastEventAt)}${drops}` }
})

async function onProject(e: Event) {
  const value = (e.target as HTMLSelectElement).value
  if (value === '__new') {
    await router.push({ name: 'new-project' })
    return
  }
  await selectProject(value)
}

async function logout() {
  await signOut()
  await router.push({ name: 'login' })
}
</script>

<template>
  <aside class="sidebar">
    <div class="brand">
      <svg width="26" height="26" viewBox="0 0 24 24" aria-hidden="true">
        <rect width="24" height="24" rx="5" fill="#1b1b1a" />
        <path d="M7 17V11M12 17V7M17 17V13" stroke="#fff" stroke-width="2.2" stroke-linecap="round" />
      </svg>
      <span>LLM Cost Tracker</span>
    </div>

    <div class="project">
      <label for="project-select">Project</label>
      <select id="project-select" :value="state.projectId ?? ''" @change="onProject">
        <option v-for="p in state.projects" :key="p.id" :value="p.id">{{ p.name }}</option>
        <option value="__new">+ New project…</option>
      </select>
    </div>

    <nav aria-label="Main">
      <RouterLink v-for="l in links" :key="l.to" :to="l.to" class="nav-link" active-class="active">
        <NavIcon :name="l.icon" />
        <span>{{ l.label }}</span>
      </RouterLink>
    </nav>

    <div class="status" role="status" aria-live="polite">
      <p class="status-title">
        <span class="live-dot" :class="{ down: !statusLine.ok }" aria-hidden="true"></span>
        {{ statusLine.title }}
      </p>
      <p v-if="statusLine.detail" class="muted small">{{ statusLine.detail }}</p>
      <p class="muted small">Self-hosted · v{{ state.status?.version ?? '…' }}</p>
      <button class="link small signout" type="button" @click="logout">Sign out</button>
    </div>
  </aside>
</template>

<style scoped>
.sidebar {
  background: #fbfbf9; border-right: 1px solid var(--line); padding: 20px 14px; display: flex; flex-direction: column;
  gap: 18px; position: sticky; top: 0; height: 100vh;
}
.brand { display: flex; align-items: center; gap: 10px; font-weight: 600; padding: 2px 6px; }
.project select { font-weight: 500; }
.project label { color: var(--muted); font-size: 12px; font-weight: 400; margin-bottom: 4px; }
nav { display: grid; gap: 4px; }
.nav-link { display: flex; align-items: center; gap: 10px; padding: 9px 12px; border-radius: 9px; color: var(--text); text-decoration: none; }
.nav-link:hover { background: var(--soft); }
.nav-link.active { background: #e9e8e2; font-weight: 500; }
.status { margin-top: auto; background: #f1f0ec; border-radius: 10px; padding: 12px 14px; display: grid; gap: 2px; }
.status-title { display: flex; align-items: center; gap: 8px; font-weight: 500; font-size: 13px; }
.signout { justify-self: start; margin-top: 6px; font-size: 13px; }

@media (max-width: 720px) {
  .sidebar { position: static; height: auto; border-right: none; border-bottom: 1px solid var(--line); gap: 12px; }
  nav { grid-template-columns: repeat(2, minmax(0, 1fr)); }
  .status { margin-top: 0; }
}
</style>
