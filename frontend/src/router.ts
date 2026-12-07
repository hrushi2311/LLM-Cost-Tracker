import { createRouter, createWebHashHistory } from 'vue-router'
import LoginView from './views/LoginView.vue'
import OverviewView from './views/OverviewView.vue'
import AgentsView from './views/AgentsView.vue'
import RunsView from './views/RunsView.vue'
import ConnectView from './views/ConnectView.vue'
import NewProjectView from './views/NewProjectView.vue'
import SettingsView from './views/SettingsView.vue'
import { restoreSession, state } from './state'

// Hash history: the server serves only index.html at "/", so deep links need no server-side routes.
export const router = createRouter({
  history: createWebHashHistory(),
  routes: [
    { path: '/login', name: 'login', component: LoginView, meta: { public: true, title: 'Sign in' } },
    { path: '/', redirect: '/overview' },
    { path: '/overview', name: 'overview', component: OverviewView, meta: { title: 'Overview' } },
    { path: '/agents/:agentId?', name: 'agents', component: AgentsView, meta: { title: 'Agents' } },
    { path: '/runs/:runId?', name: 'runs', component: RunsView, meta: { title: 'Runs' } },
    { path: '/connect', name: 'connect', component: ConnectView, meta: { title: 'Connect app' } },
    { path: '/settings', name: 'settings', component: SettingsView, meta: { title: 'Settings' } },
    { path: '/new-project', name: 'new-project', component: NewProjectView, meta: { title: 'New project' } },
    { path: '/:pathMatch(.*)*', redirect: '/overview' },
  ],
})

router.beforeEach(async (to) => {
  if (to.meta.public) return true
  if (!state.signedIn && !(await restoreSession())) {
    return { name: 'login', query: { next: to.fullPath } }
  }
  return true
})

router.afterEach((to) => {
  document.title = `${(to.meta.title as string) ?? 'Dashboard'} · LLM Cost Tracker`
})
