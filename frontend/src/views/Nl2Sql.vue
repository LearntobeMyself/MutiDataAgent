<template>
  <div class="page-shell nl2sql-page">
    <header class="page-hero">
      <div class="hero-copy">
        <p class="hero-title">自然语言转 SQL</p>
        <p class="hero-sub">先做 Schema Linking，再生成 SQL。目录是 Chinook 的 11 张表，一次只把链接到的表交给模型。</p>
      </div>
    </header>

    <section class="surface composer">
      <el-input
        v-model="question"
        type="textarea"
        :rows="3"
        :placeholder="pending ? '请补充上一问' : '请输入问题，例如：统计每种音乐类型有多少首歌曲'"
      />
      <p v-if="pending" class="hint pending">正在补充上一问：{{ pending.clarificationQuestion }}</p>
      <div class="example-chips">
        <button
          v-for="ex in examples"
          :key="ex"
          type="button"
          class="example-chip"
          :disabled="loading"
          @click="useExample(ex)"
        >{{ ex }}</button>
      </div>
      <div class="actions">
        <el-button type="primary" :loading="loading" :disabled="!question.trim()" @click="submit">提交</el-button>
      </div>
    </section>

    <el-alert v-if="error" :title="error" type="error" show-icon :closable="false" />
    <el-alert v-if="failedStep" :title="'失败位置：' + failedStep" type="warning" show-icon :closable="false" />

    <div v-if="result" class="split-panels">
      <section class="surface panel">
        <p class="panel-title">最终答案</p>
        <p class="answer">{{ finalAnswer }}</p>
        <p class="meta">执行耗时 {{ result.executionTime }} ms · 行数 {{ result.rowCount }}</p>
        <p v-if="result.error" class="error">{{ result.error }}</p>
      </section>
      <section class="surface panel">
        <p class="panel-title">SQL · 关联表</p>
        <pre class="code">{{ result.sql || '无' }}</pre>
        <p class="meta">关联表 {{ (result.linkedTables || []).join('、') || '-' }}</p>
        <p class="meta">关联依据 {{ (result.linkReasons || []).join('；') || '-' }}</p>
      </section>
    </div>

    <section v-if="rows.length" class="surface table-wrap">
      <p class="panel-title">结果表</p>
      <el-table :data="rows" stripe empty-text="无数据" size="small">
        <el-table-column
          v-for="column in columns"
          :key="column"
          :prop="column"
          :label="column"
          min-width="100"
        />
      </el-table>
    </section>

    <ExecutionTrace v-if="result?.trace" :trace="result.trace" />
  </div>
</template>

<script setup>
import { computed, ref } from 'vue'
import { askNl2Sql } from '../api/nl2sql'
import ExecutionTrace from '../components/ExecutionTrace.vue'

const examples = [
  '有多少位艺术家？',
  '每个类型有多少曲目？',
  '销量最高的 5 张专辑是哪些？'
]

const question = ref('有多少位艺术家？')
const pending = ref(null)
const loading = ref(false)
const error = ref('')
const result = ref(null)

const failedStep = computed(() => {
  const steps = result.value?.trace?.steps || []
  const failed = steps.find((step) => step && step.status === 'ERROR')
  return failed?.name || ''
})
const rows = computed(() => result.value?.rows || [])
const columns = computed(() => (rows.value[0] ? Object.keys(rows.value[0]) : []))
const finalAnswer = computed(() => {
  if (!rows.value.length) {
    return result.value?.error || '无结果'
  }
  if (rows.value.length === 1 && columns.value.length === 1) {
    const value = rows.value[0][columns.value[0]]
    return value == null ? '无' : String(value)
  }
  return '共 ' + rows.value.length + ' 行，见下方结果表'
})

function useExample(text) {
  question.value = text
  pending.value = null
}

async function submit() {
  const text = question.value.trim()
  if (!text || loading.value) {
    return
  }
  const body = pending.value
    ? {
        question: text,
        originalQuestion: pending.value.originalQuestion,
        clarificationQuestion: pending.value.clarificationQuestion
      }
    : { question: text }
  loading.value = true
  error.value = ''
  result.value = null
  try {
    const payload = await askNl2Sql(body)
    const clarification = payload.data?.clarification
    if (clarification?.clarificationQuestion) {
      pending.value = clarification
      question.value = ''
      return
    }
    pending.value = null
    result.value = payload.data
    if (!payload.success) {
      error.value = payload.message || payload.data?.error || '查询失败'
    }
  } catch (e) {
    error.value = '无法调用后端 NL2SQL 接口，请确认 Spring Boot 已启动。'
  } finally {
    loading.value = false
  }
}
</script>

<style scoped>
.composer {
  display: flex;
  flex-direction: column;
  gap: 12px;
}

.pending { margin: 0; }

.actions {
  display: flex;
  gap: 8px;
}

.panel .answer {
  margin: 0 0 8px;
  font-size: 1.35rem;
  font-weight: 700;
  letter-spacing: -0.02em;
  line-height: 1.35;
  white-space: pre-wrap;
  word-break: break-word;
}

.panel .code { margin-bottom: 10px; }

.table-wrap { overflow: hidden; }

.meta { margin: 4px 0 0; font-size: 12.5px; }
</style>
