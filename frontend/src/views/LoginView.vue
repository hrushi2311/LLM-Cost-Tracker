<script setup lang="ts">
import { ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ApiError } from '../api/client'
import { signIn } from '../state'

const route = useRoute()
const router = useRouter()
const password = ref('')
const error = ref('')
const busy = ref(false)

async function submit() {
  error.value = ''
  busy.value = true
  try {
    await signIn(password.value)
    password.value = ''
    const next = typeof route.query.next === 'string' && route.query.next.startsWith('/') ? route.query.next : '/overview'
    await router.replace(next)
  } catch (e) {
    if (e instanceof ApiError && e.code === 'rate_limited') {
      error.value = `Too many attempts. Try again in ${e.retryAfter ?? 60} seconds.`
    } else if (e instanceof ApiError && e.code === 'invalid_credentials') {
      error.value = 'Wrong password.'
    } else {
      error.value = (e as Error).message
    }
  } finally {
    busy.value = false
  }
}
</script>

<template>
  <main class="login">
    <form class="card" @submit.prevent="submit" aria-labelledby="login-title">
      <div class="brand">
        <svg width="30" height="30" viewBox="0 0 24 24" aria-hidden="true">
          <rect width="24" height="24" rx="5" fill="#1b1b1a" />
          <path d="M7 17V11M12 17V7M17 17V13" stroke="#fff" stroke-width="2.2" stroke-linecap="round" />
        </svg>
        <span>LLM Cost Tracker</span>
      </div>
      <h1 id="login-title">Sign in</h1>
      <p class="muted small">Use the admin password set in <code>TRACKER_ADMIN_PASSWORD</code>.</p>
      <div class="field">
        <label for="password">Password</label>
        <input id="password" v-model="password" type="password" autocomplete="current-password" required autofocus
          :aria-invalid="!!error" aria-describedby="login-error" />
        <p v-if="error" id="login-error" class="error-text" role="alert">{{ error }}</p>
      </div>
      <button class="primary wide" type="submit" :disabled="busy || !password">{{ busy ? 'Signing in…' : 'Sign in' }}</button>
    </form>
  </main>
</template>

<style scoped>
.login { min-height: 100vh; display: grid; place-items: center; padding: 20px; }
form { width: min(380px, 100%); display: grid; gap: 14px; padding: 28px; }
.brand { display: flex; align-items: center; gap: 10px; font-weight: 600; }
h1 { font-size: 22px; }
.field { margin: 0; }
.wide { justify-content: center; padding: 11px; }
</style>
