<script setup lang="ts">
import { ref } from 'vue'
import { useRouter } from 'vue-router'
import { api } from '../api/client'
import type { ProjectWithKey } from '../api/types'
import { loadProjects, selectProject, state } from '../state'

const router = useRouter()
const name = ref('')
const error = ref('')
const busy = ref(false)

async function create() {
  error.value = ''
  busy.value = true
  try {
    const p = await api.post<ProjectWithKey>('/api/projects', { name: name.value })
    state.revealedKey = { projectId: p.id, key: p.key }
    await loadProjects()
    await selectProject(p.id)
    await router.push('/connect')
  } catch (e) {
    error.value = (e as Error).message
  } finally {
    busy.value = false
  }
}
</script>

<template>
  <div>
    <header class="page-head">
      <div>
        <h1>{{ state.projects.length ? 'New project' : 'Create your first project' }}</h1>
        <p class="sub">A project groups the apps that share one tracker key. You get the key once, on the next screen.</p>
      </div>
    </header>
    <form class="card form" @submit.prevent="create">
      <div class="field">
        <label for="project-name">Project name</label>
        <input id="project-name" v-model="name" type="text" maxlength="100" required placeholder="support-bot" />
        <p v-if="error" class="error-text" role="alert">{{ error }}</p>
      </div>
      <button class="primary" type="submit" :disabled="busy || !name.trim()">Create project</button>
    </form>
  </div>
</template>

<style scoped>
.form { max-width: 460px; }
</style>
