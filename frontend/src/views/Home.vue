<template>
  <div class="page-shell health-page">
    <header class="page-hero surface hero-strip">
      <div class="hero-copy">
        <p class="hero-title">服务健康总览</p>
        <p class="hero-sub">数据库、向量库、缓存与解析服务是否可用。顶栏已显示页面名，此处仅作状态摘要。</p>
      </div>
      <div class="hero-actions">
        <el-tag :type="overallTagType" effect="dark" round>{{ overallLabel }}</el-tag>
        <span v-if="lastRefresh" class="refresh-meta">上次刷新 {{ lastRefresh }}</span>
        <el-button type="primary" :loading="loading" @click="loadHealth">刷新</el-button>
      </div>
    </header>

    <div class="stat-grid">
      <div class="stat-card">
        <span class="stat-label">正常</span>
        <span class="stat-value ok">{{ upCount }}</span>
        <span class="stat-note">当前 UP</span>
      </div>
      <div class="stat-card">
        <span class="stat-label">异常</span>
        <span class="stat-value" :class="{ bad: downCount > 0 }">{{ downCount }}</span>
        <span class="stat-note">DOWN / 未知</span>
      </div>
      <div class="stat-card">
        <span class="stat-label">合计</span>
        <span class="stat-value">{{ components.length }}</span>
        <span class="stat-note">已探测组件</span>
      </div>
    </div>

    <p v-if="error" class="error surface">{{ error }}</p>

    <div class="service-grid">
      <article
        v-for="item in components"
        :key="item.name"
        class="service-card surface"
        :data-status="item.status"
      >
        <div class="svc-top">
          <span class="svc-dot" :class="dotClass(item.status)" aria-hidden="true" />
          <div class="svc-name">{{ labels[item.name] || item.name }}</div>
          <el-tag size="small" :type="tagType(item.status)" effect="plain" round>
            {{ statusText(item.status) }}
          </el-tag>
        </div>
        <p class="svc-detail">{{ item.detail || '—' }}</p>
        <p class="svc-key">{{ item.name }}</p>
      </article>
    </div>
  </div>
</template>

<script setup>
import { computed, onMounted, ref } from 'vue'
import { fetchHealth } from '../api/health'

const labels = {
  app: 'Spring Boot',
  mysql: 'MySQL',
  postgres: 'PostgreSQL',
  adventureworks: 'AdventureWorks',
  redis: 'Redis',
  python: 'Python FastAPI'
}

const loading = ref(false)
const error = ref('')
const overallStatus = ref('UNKNOWN')
const components = ref([])
const lastRefresh = ref('')

const overallLabel = computed(() => '整体：' + statusText(overallStatus.value))
const overallTagType = computed(() => {
  if (overallStatus.value === 'UP') return 'success'
  if (overallStatus.value === 'DEGRADED') return 'warning'
  if (overallStatus.value === 'DOWN') return 'danger'
  return 'info'
})
const upCount = computed(() => components.value.filter((c) => c.status === 'UP').length)
const downCount = computed(() => components.value.filter((c) => c.status !== 'UP').length)

function statusText(status) {
  if (status === 'UP') return '正常'
  if (status === 'DEGRADED') return '部分可用'
  if (status === 'DOWN') return '不可用'
  return '未知'
}

function tagType(status) {
  if (status === 'UP') return 'success'
  if (status === 'DEGRADED') return 'warning'
  if (status === 'DOWN') return 'danger'
  return 'info'
}

function dotClass(status) {
  if (status === 'UP') return 'up'
  if (status === 'DEGRADED') return 'warn'
  if (status === 'DOWN') return 'down'
  return 'unknown'
}

function formatNow() {
  const d = new Date()
  const pad = (n) => String(n).padStart(2, '0')
  return `${pad(d.getHours())}:${pad(d.getMinutes())}:${pad(d.getSeconds())}`
}

async function loadHealth() {
  loading.value = true
  error.value = ''
  try {
    const payload = await fetchHealth()
    overallStatus.value = payload.data?.status || 'UNKNOWN'
    const raw = payload.data?.components || {}
    components.value = Object.entries(raw).map(([name, value]) => ({
      name,
      status: value.status,
      detail: value.detail
    }))
    lastRefresh.value = formatNow()
  } catch (e) {
    overallStatus.value = 'DOWN'
    components.value = []
    error.value = '无法读取后端健康状态，请确认 Spring Boot 已启动。'
    lastRefresh.value = formatNow()
  } finally {
    loading.value = false
  }
}

onMounted(loadHealth)
</script>

<style scoped>
.hero-strip {
  background:
    linear-gradient(135deg, color-mix(in srgb, var(--mda-primary) 10%, transparent), transparent 55%),
    var(--mda-bg-elevated);
}

.refresh-meta {
  font-size: 12px;
  color: var(--mda-text-muted);
}

.stat-value.ok { color: var(--mda-success); }
.stat-value.bad { color: var(--mda-danger); }

.service-grid {
  display: grid;
  grid-template-columns: repeat(auto-fill, minmax(220px, 1fr));
  gap: 12px;
}

.service-card {
  display: flex;
  flex-direction: column;
  gap: 8px;
  min-height: 0;
  padding: 14px 16px;
  transition: border-color var(--mda-ease), box-shadow var(--mda-ease);
}

.service-card:hover {
  border-color: color-mix(in srgb, var(--mda-primary) 35%, var(--mda-border));
  box-shadow: var(--mda-shadow);
}

.service-card[data-status='DOWN'] {
  border-color: color-mix(in srgb, var(--mda-danger) 35%, var(--mda-border));
}

.svc-top {
  display: flex;
  align-items: center;
  gap: 8px;
  min-width: 0;
}

.svc-dot {
  flex: 0 0 auto;
  width: 10px;
  height: 10px;
  border-radius: 50%;
  background: var(--mda-text-muted);
  box-shadow: 0 0 0 3px color-mix(in srgb, var(--mda-text-muted) 18%, transparent);
}

.svc-dot.up {
  background: var(--mda-success);
  box-shadow: 0 0 0 3px color-mix(in srgb, var(--mda-success) 22%, transparent);
}

.svc-dot.warn {
  background: var(--mda-warning);
  box-shadow: 0 0 0 3px color-mix(in srgb, var(--mda-warning) 22%, transparent);
}

.svc-dot.down {
  background: var(--mda-danger);
  box-shadow: 0 0 0 3px color-mix(in srgb, var(--mda-danger) 22%, transparent);
}

.svc-name {
  flex: 1;
  min-width: 0;
  font-weight: 700;
  letter-spacing: -0.01em;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.svc-detail {
  margin: 0;
  color: var(--mda-text-secondary);
  font-size: 13px;
  line-height: 1.45;
  word-break: break-word;
}

.svc-key {
  margin: 0;
  font-size: 11px;
  color: var(--mda-text-muted);
  font-family: var(--mda-mono);
}

.error.surface {
  margin: 0;
  padding: 12px 14px;
  border-color: color-mix(in srgb, var(--mda-danger) 40%, var(--mda-border));
  color: var(--mda-danger);
}
</style>
