<template>
  <span class="status-tag" :style="{ color: meta.color, background: meta.background }">{{ meta.label }}</span>
</template>

<script setup>
import { computed } from 'vue'
import { metaOf } from '@/styles/status'

const props = defineProps({ status: { type: String, default: 'NOT_READY' } })
const meta = computed(() => metaOf(props.status))
</script>

<style scoped>
.status-tag { padding: 1px 8px; border-radius: 10px; font-size: 12px; font-weight: 600; }
</style>