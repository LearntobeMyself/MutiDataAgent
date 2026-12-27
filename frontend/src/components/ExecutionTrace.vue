<template>
  <el-collapse v-if="trace" v-model="open" class="trace">
    <el-collapse-item :title="'执行过程 · ' + trace.totalElapsedMs + ' ms'" name="trace">
      <div v-for="step in trace.steps || []" :key="step.name" class="step">
        <span class="name">{{ step.name }}</span>
        <span :class="['status', step.status]">{{ step.status }}</span>
        <span class="time">{{ step.elapsedMs }} ms</span>
        <p v-for="line in detailLines(step.details)" :key="line" class="detail">{{ line }}</p>
      </div>
    </el-collapse-item>
  </el-collapse>
</template>

<script setup>
import { ref } from 'vue'

defineProps({
  trace: {
    type: Object,
    default: null
  }
})

const open = ref(['trace'])

function detailLines(details) {
  if (!details) {
    return []
  }
  return Object.entries(details).map(([key, value]) => key + ': ' + formatValue(value))
}

function formatValue(value) {
  if (Array.isArray(value)) {
    if (value.length === 0) {
      return '无'
    }
    if (typeof value[0] === 'object' && value[0] !== null) {
      return value.map((item) => {
        const name = item.documentName || ''
        const page = item.page == null ? '' : '第' + item.page + '页'
        const similarity = typeof item.similarity === 'number' ? item.similarity.toFixed(4) : ''
        return [name, page, similarity].filter(Boolean).join(' ')
      }).join('；')
    }
    return value.join('、')
  }
  if (value && typeof value === 'object') {
    return JSON.stringify(value)
  }
  return value == null || value === '' ? '无' : String(value)
}
</script>

<style scoped>
.trace { margin-top: 8px; }
.step {
  display: grid;
  grid-template-columns: 1fr auto auto;
  gap: 8px 12px;
  padding: 10px 0;
  border-bottom: 1px solid var(--mda-border);
}
.name { font-weight: 650; }
.time, .detail { color: var(--mda-text-muted); font-size: 12px; }
.detail { grid-column: 1 / -1; margin: 0; }
.status.SUCCESS { color: var(--mda-success); }
.status.ERROR, .status.REJECTED { color: var(--mda-danger); }
.status.SKIPPED { color: var(--mda-warning); }
</style>
