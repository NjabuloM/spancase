<script setup>
import { computed } from 'vue'

const results = {
  PASSED: { label: 'Passed', icon: 'M3 8l3 3 7-7' },
  FAILED: { label: 'Failed', icon: 'M4 4l8 8M4 12l8-8' },
  SKIPPED: { label: 'Skipped', icon: 'M3 4l6 4-6 4zM12 4v8' },
  NOT_EVALUATED: { label: 'Insufficient evidence', icon: 'M5 5a3 3 0 1 1 4 3c-1 .5-1 1-1 2M8 13h.01' }
}
const props = defineProps({ status: { type: String, required: true } })
const result = computed(() => {
  if (!Object.hasOwn(results, props.status)) {
    throw new Error(`Unsupported ContractResult status "${props.status}". Expected one of ${Object.keys(results).join(', ')}.`)
  }
  return results[props.status]
})
</script>

<template>
  <span class="sc-label" :data-status="status">
    <svg viewBox="0 0 16 16" aria-hidden="true">
      <path :d="result.icon" />
    </svg>
    {{ result.label }}
  </span>
</template>
