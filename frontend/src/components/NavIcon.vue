<script setup lang="ts">
defineProps<{ name: 'grid' | 'bot' | 'list' | 'plug' | 'gear' }>()
</script>

<template>
  <svg width="18" height="18" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.7"
    stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
    <template v-if="name === 'grid'">
      <rect x="4" y="4" width="6.5" height="6.5" rx="1.5" /><rect x="13.5" y="4" width="6.5" height="6.5" rx="1.5" />
      <rect x="4" y="13.5" width="6.5" height="6.5" rx="1.5" /><rect x="13.5" y="13.5" width="6.5" height="6.5" rx="1.5" />
    </template>
    <template v-else-if="name === 'bot'">
      <rect x="4.5" y="8" width="15" height="11" rx="2.5" /><path d="M12 8V5M9.5 13h.01M14.5 13h.01" />
    </template>
    <template v-else-if="name === 'list'">
      <path d="M5 7h14M5 12h10M5 17h7" />
    </template>
    <template v-else-if="name === 'gear'">
      <path d="M4 7h10M18 7h2M4 17h4M12 17h8" /><circle cx="16" cy="7" r="2" /><circle cx="10" cy="17" r="2" />
    </template>
    <template v-else>
      <path d="M9 4v5M15 4v5M7 9h10v3a5 5 0 0 1-10 0V9zM12 17v3" />
    </template>
  </svg>
</template>
