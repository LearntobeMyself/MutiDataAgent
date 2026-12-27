<template>
  <div class="page-shell settings-page">
    <header class="page-hero">
      <div class="hero-copy">
        <p class="hero-title">国内大模型（OpenAI 兼容）</p>
        <p class="hero-sub">密钥保存在服务端 `.env`，不会打进前端包。留空 API Key 则保留服务端已有密钥。</p>
      </div>
      <div class="hero-actions">
        <el-tag :type="configured ? 'success' : 'warning'" effect="dark" round>
          {{ configured ? '已配置' : '未配置' }}
        </el-tag>
      </div>
    </header>

    <el-card class="settings-card surface-card" v-loading="loading" shadow="never">
      <el-form label-position="top" class="settings-form" @submit.prevent>
        <div class="form-grid">
          <el-form-item label="服务商">
            <el-select v-model="form.provider" style="width: 100%" @change="onProviderChange">
              <el-option
                v-for="p in providers"
                :key="p.id"
                :label="p.name"
                :value="p.id"
              />
            </el-select>
          </el-form-item>
          <el-form-item label="模型名称">
            <el-input v-model="form.model" placeholder="deepseek-chat" />
          </el-form-item>
          <el-form-item label="API Base URL" class="span-2">
            <el-input v-model="form.baseUrl" placeholder="https://api.deepseek.com" />
          </el-form-item>
          <el-form-item :label="keyLabel" class="span-2">
            <el-input
              v-model="form.apiKey"
              type="password"
              show-password
              autocomplete="new-password"
              :placeholder="keyPlaceholder"
            />
            <p class="hint">留空则保留服务端已有密钥。完整密钥不会回传前端。</p>
          </el-form-item>
        </div>
        <div class="actions">
          <el-button type="primary" :loading="saving" @click="save">保存并立即生效</el-button>
          <el-button :disabled="loading || saving" @click="load">刷新</el-button>
        </div>
        <el-alert
          v-if="message"
          :title="message"
          :type="error ? 'error' : 'success'"
          show-icon
          :closable="false"
          class="flash"
        />
      </el-form>
    </el-card>
  </div>
</template>

<script setup>
import { computed, onMounted, reactive, ref } from 'vue'
import { fetchLlmSettings, saveLlmSettings } from '../api/llm'

const loading = ref(false)
const saving = ref(false)
const error = ref(false)
const message = ref('')
const configured = ref(false)
const providers = ref([])
const masked = ref('')

const form = reactive({
  provider: 'deepseek',
  baseUrl: '',
  model: '',
  apiKey: ''
})

const keyLabel = computed(() => (masked.value ? `API Key（当前 ${masked.value}）` : 'API Key'))
const keyPlaceholder = computed(() => (masked.value ? '留空保留现有密钥' : '必填'))

function onProviderChange(id) {
  const p = providers.value.find((item) => item.id === id)
  if (!p) return
  if (!form.baseUrl || providers.value.some((x) => x.baseUrl === form.baseUrl)) {
    form.baseUrl = p.baseUrl
  }
  if (!form.model || providers.value.some((x) => x.defaultModel === form.model)) {
    form.model = p.defaultModel
  }
}

async function load() {
  loading.value = true
  message.value = ''
  error.value = false
  try {
    const payload = await fetchLlmSettings()
    const data = payload?.data || {}
    providers.value = Array.isArray(data.providers) ? data.providers : []
    form.provider = data.provider || 'deepseek'
    form.baseUrl = data.baseUrl || ''
    form.model = data.model || ''
    form.apiKey = ''
    masked.value = data.apiKeyMasked || ''
    configured.value = Boolean(data.configured)
    if (!payload?.success) {
      error.value = true
      message.value = payload?.message || '读取失败'
    }
  } catch (e) {
    error.value = true
    message.value = '无法读取模型配置，请确认后端已启动'
  } finally {
    loading.value = false
  }
}

async function save() {
  saving.value = true
  message.value = ''
  error.value = false
  try {
    const payload = await saveLlmSettings({
      provider: form.provider,
      baseUrl: form.baseUrl,
      model: form.model,
      apiKey: form.apiKey
    })
    if (!payload?.success) {
      error.value = true
      message.value = payload?.message || '保存失败'
      return
    }
    const data = payload.data || {}
    masked.value = data.apiKeyMasked || ''
    configured.value = Boolean(data.configured)
    form.apiKey = ''
    message.value = '已保存并生效（密钥仅存服务端 .env）'
  } catch (e) {
    error.value = true
    message.value = '保存失败，请检查网络与后端日志'
  } finally {
    saving.value = false
  }
}

onMounted(load)
</script>

<style scoped>
.settings-page {
  max-width: 720px;
}

.settings-card {
  background: var(--mda-bg-elevated);
}

.settings-card :deep(.el-card__body) {
  padding: 18px 20px;
}

.form-grid {
  display: grid;
  grid-template-columns: 1fr 1fr;
  gap: 4px 16px;
}

.form-grid .span-2 {
  grid-column: 1 / -1;
}

.hint {
  margin: 6px 0 0;
  font-size: 12px;
  color: var(--mda-text-muted);
}

.actions {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px;
  margin-top: 8px;
}

.actions :deep(.el-button) {
  min-height: var(--mda-touch);
  height: var(--mda-touch);
  padding: 0 16px;
  font-size: 14px;
  line-height: 1;
  box-sizing: border-box;
}

.flash { margin-top: 14px; }

@media (max-width: 640px) {
  .form-grid { grid-template-columns: 1fr; }
  .form-grid .span-2 { grid-column: auto; }
}
</style>
