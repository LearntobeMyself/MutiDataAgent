<template>
  <div class="page-shell rag-page">
    <header class="page-hero">
      <div class="hero-copy">
        <p class="hero-title">基于已入库文档作答</p>
        <p class="hero-sub">问题会先做向量检索，再只根据命中的文档片段回答。</p>
      </div>
    </header>

    <section class="surface composer">
      <el-input
        v-model="question"
        type="textarea"
        :rows="3"
        placeholder="输入要问文档的问题"
      />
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
        <el-button type="primary" :loading="loading" :disabled="!question.trim()" @click="submit">提问</el-button>
      </div>
    </section>

    <el-alert v-if="error" :title="error" type="error" show-icon :closable="false" />
    <el-alert v-if="failedStep" :title="'失败位置：' + failedStep" type="warning" show-icon :closable="false" />

    <template v-if="result">
      <div class="split-panels">
        <section class="surface panel">
          <p class="panel-title">最终答案</p>
          <p class="answer">{{ result.answer || '无' }}</p>
          <p v-if="result.elapsedMs" class="meta">合计 {{ result.elapsedMs.total }} ms</p>
        </section>
        <section class="surface panel">
          <p class="panel-title">检索耗时</p>
          <div v-if="result.elapsedMs" class="timing-grid">
            <div class="timing"><span>Embedding</span><strong>{{ result.elapsedMs.embedding }} ms</strong></div>
            <div class="timing"><span>检索</span><strong>{{ result.elapsedMs.retrieval }} ms</strong></div>
            <div class="timing"><span>LLM</span><strong>{{ result.elapsedMs.llm }} ms</strong></div>
            <div class="timing"><span>合计</span><strong>{{ result.elapsedMs.total }} ms</strong></div>
          </div>
          <p v-else class="hint">暂无耗时数据</p>
        </section>
      </div>

      <section class="surface">
        <p class="panel-title">命中片段（超过阈值）</p>
        <p v-if="usedSources.length === 0" class="hint">没有超过阈值的片段</p>
        <article v-for="(source, index) in usedSources" :key="source.chunkId || index" class="source">
          <div class="source-head">
            <strong>{{ source.documentName }}</strong>
            <el-tag size="small" type="success" effect="plain" round>相似度 {{ formatSimilarity(source.similarity) }}</el-tag>
          </div>
          <p class="meta">第 {{ source.page }} 页 · 章节 {{ source.section || '无' }}</p>
          <p class="excerpt">{{ source.content }}</p>
        </article>
      </section>

      <section v-if="otherSources.length" class="surface">
        <p class="panel-title">其余检索结果（低于阈值）</p>
        <article v-for="(source, index) in otherSources" :key="source.chunkId || 'o-' + index" class="source muted">
          <div class="source-head">
            <strong>{{ source.documentName }}</strong>
            <el-tag size="small" type="info" effect="plain" round>相似度 {{ formatSimilarity(source.similarity) }}</el-tag>
          </div>
          <p class="meta">第 {{ source.page }} 页 · 章节 {{ source.section || '无' }} · 未交给模型</p>
          <p class="excerpt">{{ source.content }}</p>
        </article>
      </section>

      <ExecutionTrace v-if="result.trace" :trace="result.trace" />
    </template>
  </div>
</template>

<script setup>
import { computed, ref } from 'vue'
import { askRag } from '../api/rag'
import ExecutionTrace from '../components/ExecutionTrace.vue'

const examples = [
  '权利法案的主要内容是什么？',
  'Chinook 笔记里提到了哪些表？',
  '这份文档里有哪些统计数字？'
]

const question = ref('')
const loading = ref(false)
const error = ref('')
const result = ref(null)

const failedStep = computed(() => {
  const steps = result.value?.trace?.steps || []
  const failed = steps.find((step) => step && step.status === 'ERROR')
  return failed?.name || ''
})
const usedSources = computed(() => (result.value?.sources || []).filter((source) => source.aboveThreshold))
const otherSources = computed(() => (result.value?.sources || []).filter((source) => !source.aboveThreshold))

function formatSimilarity(value) {
  if (typeof value !== 'number') {
    return '-'
  }
  return value.toFixed(4)
}

function useExample(text) {
  question.value = text
}

async function submit() {
  const text = question.value.trim()
  if (!text) {
    return
  }
  loading.value = true
  error.value = ''
  result.value = null
  try {
    const payload = await askRag(text)
    result.value = payload.data
    if (!payload.success) {
      error.value = payload.message || payload.data?.error || '问答失败'
    }
  } catch (e) {
    error.value = '无法调用文档问答接口，请确认 Spring Boot 和 FastAPI 已启动。'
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

.actions { display: flex; gap: 8px; }

.answer {
  margin: 0 0 8px;
  font-size: 15.5px;
  line-height: 1.6;
  white-space: pre-wrap;
  word-break: break-word;
}

.timing-grid {
  display: grid;
  grid-template-columns: 1fr 1fr;
  gap: 10px;
}

.timing {
  display: flex;
  flex-direction: column;
  gap: 2px;
  padding: 10px 12px;
  background: var(--mda-bg-soft);
  border: 1px solid var(--mda-border);
  border-radius: var(--mda-radius-sm);
}

.timing span {
  font-size: 11px;
  color: var(--mda-text-muted);
}

.timing strong {
  font-size: 14px;
  letter-spacing: -0.02em;
}

.source {
  margin: 0 0 12px;
  padding: 12px 14px;
  border: 1px solid var(--mda-border);
  border-radius: var(--mda-radius);
  background: var(--mda-bg-soft);
}

.source.muted { opacity: 0.92; }

.source:last-child { margin-bottom: 0; }

.source-head {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  margin-bottom: 4px;
}

.excerpt {
  margin: 8px 0 0;
  white-space: pre-wrap;
  word-break: break-word;
  color: var(--mda-text-secondary);
  font-size: 13px;
  line-height: 1.5;
}

.meta { margin: 0; font-size: 12.5px; }
</style>
