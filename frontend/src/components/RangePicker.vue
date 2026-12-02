<script setup lang="ts">
import { RANGE_CHOICES, type RangeDays } from '../lib/range'

defineProps<{ modelValue: RangeDays }>()
defineEmits<{ 'update:modelValue': [value: RangeDays] }>()
</script>

<template>
  <div class="segmented" role="group" aria-label="Date range">
    <button v-for="d in RANGE_CHOICES" :key="d" type="button" :aria-pressed="modelValue === d"
      @click="$emit('update:modelValue', d)">{{ d }} days</button>
  </div>
</template>
