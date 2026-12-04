// App-wide state: sign-in, the selected project, its agents (for colours) and the live status poll.

import { computed, reactive } from 'vue'
import { api, query, setCsrfToken } from './api/client'
import type { AgentView, Agents, AlertView, Project, Status } from './api/types'
import { agentColors, GREY } from './lib/colors'

const PROJECT_KEY = 'llmct.project'

export const state = reactive({
  signedIn: false,
  projects: [] as Project[],
  projectId: null as string | null,
  /** Every agent of the project (no date filter), for colours and names. */
  agents: [] as AgentView[],
  status: null as Status | null,
  /** The project's recent budget alerts (the banner shows those of the running period). */
  alerts: [] as AlertView[],
  statusError: false,
  /** A full key the admin just created or rotated; shown once, kept only in memory. */
  revealedKey: null as { projectId: string; key: string } | null,
})

export const project = computed(() => state.projects.find((p) => p.id === state.projectId) ?? null)

export const colors = computed(() => agentColors(state.agents))

export function colorOf(agentId: string | null | undefined): string {
  return (agentId && colors.value.get(agentId)) || GREY
}

export async function restoreSession(): Promise<boolean> {
  try {
    const s = await api.get<{ csrfToken: string }>('/api/auth/session')
    setCsrfToken(s.csrfToken)
    state.signedIn = true
    return true
  } catch {
    state.signedIn = false
    return false
  }
}

export async function signIn(password: string): Promise<void> {
  const s = await api.post<{ csrfToken: string }>('/api/auth/login', { password })
  setCsrfToken(s.csrfToken)
  state.signedIn = true
}

export async function signOut(): Promise<void> {
  try {
    await api.post('/api/auth/logout')
  } finally {
    setCsrfToken(null)
    state.signedIn = false
    state.projects = []
    state.agents = []
  }
}

export async function loadProjects(): Promise<void> {
  state.projects = await api.get<Project[]>('/api/projects')
  const saved = localStorage.getItem(PROJECT_KEY)
  const pick = state.projects.find((p) => p.id === (state.projectId ?? saved)) ?? state.projects[0] ?? null
  await selectProject(pick?.id ?? null)
}

export async function selectProject(id: string | null): Promise<void> {
  state.projectId = id
  if (id) {
    localStorage.setItem(PROJECT_KEY, id)
  }
  await Promise.all([loadAgents(), pollStatus()])
}

/** All agents, over the longest range the API allows, so colours cover every agent of the project. */
export async function loadAgents(): Promise<void> {
  if (!state.projectId) {
    state.agents = []
    return
  }
  const from = new Date(Date.now() - 399 * 86_400_000).toISOString()
  const res = await api.get<Agents>(`/api/projects/${state.projectId}/agents${query({ from })}`)
  state.agents = res.agents
}

export async function pollStatus(): Promise<void> {
  if (!state.signedIn) return
  try {
    state.status = await api.get<Status>(`/api/status${query({ projectId: state.projectId })}`)
    state.statusError = false
    if (state.projectId) {
      state.alerts = await api.get<AlertView[]>(`/api/projects/${state.projectId}/alerts`)
    }
  } catch {
    state.statusError = true
  }
}
