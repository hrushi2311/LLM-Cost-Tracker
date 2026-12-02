<script setup lang="ts">
import { computed, ref } from 'vue'
import { api } from '../api/client'
import type { ProjectWithKey } from '../api/types'
import { envSnippet, longMask, proxyBaseUrl, shortMask, slug, type Provider } from '../lib/connect'
import { project, state } from '../state'

const origin = window.location.origin
const agentName = ref('billing-agent')
const provider = ref<Provider>('openai')
const copied = ref('')
const rotating = ref(false)
const rotateError = ref('')
const confirmDialog = ref<HTMLDialogElement | null>(null)
const showFull = ref(false)

/** The full key exists only right after creation or rotation in this browser session. */
const fullKey = computed(() =>
  state.revealedKey && state.revealedKey.projectId === state.projectId ? state.revealedKey.key : null,
)
const keyField = computed(() =>
  showFull.value && fullKey.value ? fullKey.value : longMask(project.value?.keyMasked ?? 'trk_…????'),
)
const keyShort = computed(() => (fullKey.value && showFull.value ? fullKey.value : shortMask(project.value?.keyMasked ?? '')))
const snippet = computed(() => envSnippet(origin, provider.value, agentName.value, keyShort.value))
const agentSlug = computed(() => slug(agentName.value) || 'your-agent')

async function copy(text: string, what: string) {
  try {
    await navigator.clipboard.writeText(text)
    copied.value = what
    window.setTimeout(() => (copied.value = ''), 1500)
  } catch {
    copied.value = ''
  }
}

async function rotate() {
  confirmDialog.value?.close()
  if (!state.projectId) return
  rotating.value = true
  rotateError.value = ''
  try {
    const res = await api.post<ProjectWithKey>(`/api/projects/${state.projectId}/rotate-key`)
    state.revealedKey = { projectId: res.id, key: res.key }
    const p = state.projects.find((x) => x.id === res.id)
    if (p) p.keyMasked = res.keyMasked
    showFull.value = true
  } catch (e) {
    rotateError.value = (e as Error).message
  } finally {
    rotating.value = false
  }
}
</script>

<template>
  <div class="stack">
    <section class="card step" aria-labelledby="step1">
      <h2 id="step1"><span class="n">1</span> Project key</h2>
      <div class="key-row">
        <code class="key-field" aria-label="Project key">{{ keyField }}</code>
        <button type="button" :disabled="!fullKey" :title="fullKey ? '' : 'Only the hash is stored. Rotate to get a new key you can copy.'"
          @click="showFull = !showFull">{{ showFull && fullKey ? 'Hide' : 'Reveal' }}</button>
        <button type="button" :disabled="!fullKey" @click="fullKey && copy(fullKey, 'key')">
          {{ copied === 'key' ? 'Copied' : 'Copy' }}
        </button>
        <button type="button" class="danger-link" :disabled="rotating" @click="confirmDialog?.showModal()">Rotate</button>
      </div>
      <p class="muted small">
        Sent as the <code>X-Tracker-Key</code> header. Stored only as a hash<template v-if="!fullKey">, so the full key
        is shown only once, when it is created or rotated</template>.
      </p>
      <p v-if="fullKey" class="warn small">Copy this key now: it will not be shown again after you leave the page.</p>
      <p v-if="rotateError" class="error-text" role="alert">{{ rotateError }}</p>
    </section>

    <section class="card step" aria-labelledby="step2">
      <h2 id="step2"><span class="n">2</span> Point your app at the tracker</h2>
      <div class="table-wrap">
        <table class="urls">
          <tbody>
            <tr><th scope="row">OpenAI</th><td class="mono">{{ proxyBaseUrl(origin, 'openai') }}</td></tr>
            <tr><th scope="row">Anthropic</th><td class="mono">{{ proxyBaseUrl(origin, 'anthropic') }}</td></tr>
          </tbody>
        </table>
      </div>
      <p class="muted small">That alone gives cost per model, and agents are grouped automatically by system-prompt fingerprint.</p>
    </section>

    <section class="card step" aria-labelledby="step3">
      <h2 id="step3"><span class="n">3</span> Name your agents <span class="chip">Optional · config only</span></h2>
      <label for="agent-name">Agent name</label>
      <div class="builder">
        <input id="agent-name" v-model="agentName" type="text" autocomplete="off" spellcheck="false" />
        <div class="segmented" role="group" aria-label="Provider">
          <button type="button" :aria-pressed="provider === 'openai'" @click="provider = 'openai'">OpenAI</button>
          <button type="button" :aria-pressed="provider === 'anthropic'" @click="provider = 'anthropic'">Anthropic</button>
        </div>
      </div>
      <pre class="code" aria-live="polite"><template v-for="(line, i) in snippet.split('\n')" :key="i"><span :class="{ c: line.startsWith('#') }">{{ line }}</span>
</template></pre>
      <div class="actions"><button type="button" @click="copy(snippet, 'env')">{{ copied === 'env' ? 'Copied' : 'Copy .env' }}</button></div>
      <p class="muted small">
        The agent appears on the Agents page after its first call. No registration needed. If your framework shares
        one client across agents, send <code>X-Tracker-Agent: {{ agentSlug }}</code> instead.
      </p>
    </section>

    <section class="card step" aria-labelledby="step4">
      <h2 id="step4"><span class="n">4</span> Group calls into runs <span class="chip warn">Optional · small code change</span></h2>
      <p class="muted small">
        Send the same run ID on every call made while handling one request, to see the cost of a whole multi-agent workflow.
      </p>
      <pre class="code">X-Tracker-Run-Id: ticket-4821</pre>
      <RouterLink to="/runs" class="small">See runs</RouterLink>
    </section>

    <dialog ref="confirmDialog" aria-labelledby="rotate-title">
      <h2 id="rotate-title">Rotate the project key?</h2>
      <p class="muted">The current key stops working immediately. Apps using it get 401 until you update them.</p>
      <div class="actions">
        <button type="button" @click="confirmDialog?.close()">Cancel</button>
        <button type="button" class="primary" @click="rotate">Rotate key</button>
      </div>
    </dialog>
  </div>
</template>

<style scoped>
.step { display: grid; gap: 12px; }
.step h2 { display: flex; align-items: center; gap: 10px; flex-wrap: wrap; }
.n { color: var(--muted); font-weight: 500; font-size: 13px; }
.key-row { display: flex; gap: 8px; align-items: center; flex-wrap: wrap; }
.key-field { flex: 1 1 260px; background: var(--soft); border: 1px solid var(--line); border-radius: 9px; padding: 10px 14px;
  overflow-wrap: anywhere; }
.urls { border: 1px solid var(--line); border-radius: 10px; border-collapse: separate; overflow: hidden; }
.urls th { width: 200px; background: #f7f6f2; color: var(--muted); font-weight: 400; border-bottom: 1px solid var(--line); }
.urls td { border-bottom: 1px solid var(--line); }
.urls tr:last-child th, .urls tr:last-child td { border-bottom: none; }
.builder { display: flex; gap: 8px; flex-wrap: wrap; }
.builder input { flex: 1 1 240px; width: auto; }
pre.code { white-space: pre; }
.actions { margin-top: -4px; }
</style>
