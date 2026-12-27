<template>
  <div class="ask-chat">
    <div class="chat-scroll" ref="scrollEl">
      <!-- Empty state -->
      <div v-if="!submitted && !pending && !thread.length" class="empty-hero">
        <h2 class="empty-title">有什么可以帮你？</h2>
        <p class="empty-sub">问数 · 文档问答 · 跨源融合。默认 Chinook。</p>
        <p class="hint session-hint" data-testid="session-scope">会话仅在当前服务进程内有效；重启或空闲约 30 分钟后失效。</p>
        <div class="chip-grid">
          <button
            v-for="item in scenarios"
            :key="item.question"
            type="button"
            class="chip"
            :disabled="loading"
            @click="runScenario(item.question)"
          >
            <span class="chip-title">{{ item.title }}</span>
            <span class="chip-note">{{ item.note }}</span>
          </button>
        </div>
        <el-collapse class="samples-fold">
          <el-collapse-item title="结果样例（查询可视化示意，非文档识图）" name="samples">
            <ResultChartSamples />
          </el-collapse-item>
        </el-collapse>
      </div>

      <!-- Completed multi-turn thread (user + assistant bubbles) -->
      <div
        v-for="(item, tIndex) in thread"
        :key="'t-' + tIndex"
        class="msg-stack"
        data-testid="thread-turn"
      >
        <div class="msg user">
          <div class="bubble" data-testid="user-bubble">{{ item.question }}</div>
        </div>

        <template v-if="item.kind === 'clarify'">
          <div class="msg assistant" data-testid="clarify">
            <div class="bubble">
              <p class="bubble-label">还差点信息</p>
              <p class="clarify-main">{{ item.clarification.clarificationQuestion }}</p>
              <p v-if="clarifySlots(item.clarification).length" class="slot-row">
                <span class="slot-label">已认出</span>
                <el-tag v-for="slot in clarifySlots(item.clarification)" :key="slot.name" effect="plain" round size="small">{{ slotLabel(slot.name) }}：{{ slot.value }}</el-tag>
              </p>
              <p v-if="clarifyMissing(item.clarification).length" class="slot-row">
                <span class="slot-label">还缺</span>
                <el-tag v-for="name in clarifyMissing(item.clarification)" :key="name" type="warning" round size="small">{{ slotLabel(name) }}</el-tag>
              </p>
              <div v-if="parseClarifyExamples(item.clarification.clarificationQuestion).length" class="clarify-examples" data-testid="clarify-examples">
                <button
                  v-for="ex in parseClarifyExamples(item.clarification.clarificationQuestion)"
                  :key="ex"
                  type="button"
                  class="clarify-chip"
                  :disabled="loading"
                  @click.stop.prevent="useClarifyExample(ex)"
                >{{ ex }}</button>
              </div>
            </div>
          </div>
        </template>

        <template v-else-if="item.kind === 'answer'">
          <div class="msg assistant">
            <div class="bubble answer-bubble">
              <el-alert
                v-if="item.intercepted"
                data-testid="reject-alert"
                type="error"
                show-icon
                :closable="false"
                :title="rejectAlertTitle(item)"
                class="block-alert"
              >
                <p class="answer" data-testid="answer">{{ item.rejectionText }}</p>
              </el-alert>
              <template v-else>
                <p class="bubble-label">答案 <span class="pill">{{ item.intent || 'ASK' }}</span></p>
                <div class="answer answer-md" data-testid="answer" v-html="item.answerHtml"></div>
              </template>
            </div>
          </div>

          <template v-if="!item.intercepted && item.evidenceBlocks && item.evidenceBlocks.length">
            <div
              v-for="(block, index) in item.evidenceBlocks"
              :key="'e-' + tIndex + '-' + index"
              class="msg assistant"
              :data-testid="'evidence-' + block.kind"
            >
              <div class="bubble evidence-bubble">
                <template v-if="block.kind === 'sql'">
                  <el-collapse class="evidence-fold">
                    <el-collapse-item :title="sqlEvidenceTitle(block)" :name="'sql-' + tIndex + '-' + index">
                      <pre class="code">{{ block.sql || '无' }}</pre>
                      <p v-if="block.error" class="error">{{ block.error }}</p>
                      <div v-if="block.chart" class="bars">
                        <p class="hint">查询结果柱状图（非文档图表识别）</p>
                        <div v-for="(point, pointIndex) in block.chart.points" :key="pointIndex" class="bar-row">
                          <span class="bar-label">{{ point.label }}</span>
                          <span class="bar-track"><span class="bar-fill" :style="{ width: point.width }"></span></span>
                          <span class="bar-value">{{ point.value }}</span>
                        </div>
                      </div>
                      <div v-if="block.rows.length" class="table-card">
                        <el-table :data="block.rows" stripe empty-text="无结果" size="small">
                          <el-table-column v-for="column in block.columns" :key="column" :prop="column" :label="column" />
                        </el-table>
                      </div>
                    </el-collapse-item>
                  </el-collapse>
                </template>
                <template v-else>
                  <el-collapse class="evidence-fold">
                    <el-collapse-item title="文档依据 / 引用" :name="'rag-' + tIndex + '-' + index">
                      <p v-if="block.sources.length === 0" class="hint">没有可用的章节原文。</p>
                      <article v-for="(source, sourceIndex) in block.sources" :key="source.chunkId || sourceIndex" class="cite">
                        <p class="cite-title"><strong>{{ source.documentName || '未知文档' }}</strong></p>
                        <p class="meta">第 {{ source.page ?? '-' }} 页 · 章节 {{ source.section || '无' }}</p>
                        <p class="content">{{ source.content || '无' }}</p>
                      </article>
                    </el-collapse-item>
                  </el-collapse>
                </template>
              </div>
            </div>
          </template>

          <div v-if="item.routeSteps && item.routeSteps.length" class="msg assistant">
            <div class="bubble evidence-bubble">
              <el-collapse class="evidence-fold">
                <el-collapse-item title="推理步骤" :name="'route-' + tIndex">
                  <ol class="timeline">
                    <li v-for="(step, index) in item.routeSteps" :key="stepKey(step, index)">
                      <span :class="['mark', step.status]">{{ mark(step.status) }}</span>
                      <span class="name">{{ stepTitle(step) }}</span>
                      <span v-if="toolPhrase(step)" class="chip-mini">{{ toolPhrase(step) }}</span>
                      <span class="meta">{{ statusText(step.status) }}</span>
                      <span v-if="stepAt(step) != null" class="meta">{{ stepAt(step) }} ms</span>
                    </li>
                  </ol>
                </el-collapse-item>
              </el-collapse>
            </div>
          </div>
        </template>

        <template v-else-if="item.kind === 'error'">
          <div class="msg assistant">
            <el-alert data-testid="ask-error" :title="item.error" type="error" show-icon :closable="false" class="block-alert" />
          </div>
        </template>
      </div>

      <div v-if="loading" class="msg assistant">
        <div class="bubble loading-bubble">
          <div class="stream-status">
            <span class="dot" /><span class="dot" /><span class="dot" />
            <span>{{ streamStatus || '正在推理…' }}</span>
          </div>
          <ul v-if="streamSteps.length" class="stream-steps" data-testid="stream-steps">
            <li v-for="(step, i) in streamSteps" :key="i" :class="{ current: i === streamSteps.length - 1 }">
              {{ step }}
            </li>
          </ul>
          <p v-if="streamAnswer" class="answer stream-answer" data-testid="stream-answer">
            {{ streamAnswer }}<span class="cursor" aria-hidden="true" />
          </p>
        </div>
      </div>

      <!-- Active clarification only when not already the last thread bubble -->
      <div
        v-if="pending && !loading && !lastThreadIsClarify"
        class="msg-stack"
        data-testid="clarify"
      >
        <div class="msg user" v-if="pending.originalQuestion">
          <div class="bubble">{{ pending.originalQuestion }}</div>
        </div>
        <div class="msg assistant">
          <div class="bubble">
            <p class="bubble-label">还差点信息</p>
            <p class="clarify-main">{{ pending.clarificationQuestion }}</p>
            <p v-if="knownSlots.length" class="slot-row">
              <span class="slot-label">已认出</span>
              <el-tag v-for="slot in knownSlots" :key="slot.name" effect="plain" round size="small">{{ slotLabel(slot.name) }}：{{ slot.value }}</el-tag>
            </p>
            <p v-if="missingSlots.length" class="slot-row">
              <span class="slot-label">还缺</span>
              <el-tag v-for="name in missingSlots" :key="name" type="warning" round size="small">{{ slotLabel(name) }}</el-tag>
            </p>
            <div v-if="clarifyExamples.length" class="clarify-examples" data-testid="clarify-examples">
              <button
                v-for="ex in clarifyExamples"
                :key="ex"
                type="button"
                class="clarify-chip"
                :disabled="loading"
                @click.stop.prevent="useClarifyExample(ex)"
              >{{ ex }}</button>
            </div>
          </div>
        </div>
      </div>
    </div>

    <!-- Composer dock (flex sibling, above scroll) -->
    <div class="composer-dock">
      <div class="composer-card">
        <div class="composer-top">
          <el-select v-model="catalog" class="catalog" data-testid="catalog" :disabled="loading" size="small">
            <el-option label="Chinook" value="chinook" />
            <el-option label="AdventureWorks" value="adventureworks" />
          </el-select>
          <el-button v-if="thread.length || pending" text :disabled="loading" @click="newSession">新对话</el-button>
        </div>
        <el-input
          ref="composerInput"
          v-model="question"
          type="textarea"
          :rows="3"
          :placeholder="inputPlaceholder"
          class="composer-input"
          resize="none"
          @keydown.ctrl.enter="submit"
          @keydown.enter.exact.prevent="submit"
        />
        <div class="composer-bottom">
          <span class="hint tip">Enter 发送 · Shift+Enter 换行</span>
          <button
            type="button"
            class="send-btn"
            data-testid="ask-submit"
            :disabled="loading || !question.trim()"
            @click.stop.prevent="submit"
          >
            <span v-if="loading" class="send-spin" aria-hidden="true" />
            {{ loading ? '发送中…' : '发送' }}
          </button>
        </div>
      </div>
    </div>
  </div>
</template>

<script setup>
import { computed, nextTick, onMounted, onUnmounted, ref, watch } from 'vue'
import { ask, askStream, askStatus } from '../api/ask'
import ExecutionTrace from '../components/ExecutionTrace.vue'
import ResultChartSamples from '../components/ResultChartSamples.vue'

const scenarios = [
  {
    title: '单表问数',
    note: '艺术家人数',
    question: '一共有多少位艺术家？'
  },
  {
    title: '多表问数',
    note: '客户与发票',
    question: '客户 Astrid Gruber 的发票总额是多少？'
  },
  {
    title: '文档问答',
    note: '音箱手册',
    question: 'What is the maximum wireless range of the Portable BT Speaker, and what Bluetooth version does it support?'
  },
  {
    title: '章节溯源',
    note: '防潮章节',
    question: '梅雨季防潮要放入什么？'
  },
  {
    title: '跨源',
    note: '先查库再引用说明',
    question: '专辑数量最多的艺术家是谁？再根据文档说明引用对他演奏特点的原句。'
  },
  {
    title: '澄清',
    note: '缺时间和对象',
    question: '增长率是多少？'
  },
  {
    title: '安全拦截',
    note: '只读拒绝',
    question: '删除所有艺术家'
  }
]

const catalog = ref('chinook')
const question = ref('')
const pending = ref(null)
const sessionId = ref(crypto.randomUUID())
const lastUserText = ref('')
const turns = ref([])
const thread = ref([])
const loading = ref(false)
const submitted = ref(false)
const error = ref('')
const payload = ref(null)
const streamStatus = ref('')
const streamSteps = ref([])
const streamAnswer = ref('')
const composerInput = ref(null)
const scrollEl = ref(null)
const streamAbort = ref(null)

onMounted(() => {
  loading.value = false
})

onUnmounted(() => {
  if (streamAbort.value) {
    streamAbort.value.abort()
    streamAbort.value = null
  }
})

const data = computed(() => payload.value?.data ?? null)
const knownSlots = computed(() => {
  const slots = pending.value?.slots
  if (!slots || typeof slots !== 'object') {
    return []
  }
  return Object.entries(slots)
    .filter(([, value]) => value != null && String(value).trim() !== '')
    .map(([name, value]) => ({ name, value: String(value) }))
})
const missingSlots = computed(() => {
  const raw = Array.isArray(pending.value?.missing) ? pending.value.missing : []
  // Legacy opaque stop tag — never show「停止」as the only hint.
  return raw.filter((name) => name && name !== '停止')
})
const clarifyExamples = computed(() => parseClarifyExamples(pending.value?.clarificationQuestion))
/** Avoid rendering pending clarify twice when it is already the last thread item. */
const lastThreadIsClarify = computed(() => {
  const list = thread.value
  return Array.isArray(list) && list.length > 0 && list[list.length - 1]?.kind === 'clarify'
})

/** Always show what the user typed — never the backend rewrite / resolvedQuestion. */
const displayUserQuestion = computed(() => {
  const typed = (lastUserText.value || '').trim()
  if (typed) return typed
  const fromTurns = Array.isArray(turns.value) && turns.value.length
    ? String(turns.value[turns.value.length - 1]?.question || '').trim()
    : ''
  if (fromTurns) return fromTurns
  return String(data.value?.question || question.value || '').trim()
})

const inputPlaceholder = computed(() => {
  if (missingSlots.value.length) {
    return '请补充：' + missingSlots.value.map(slotLabel).join('、')
  }
  return '请输入问题'
})

function slotLabel(name) {
  const labels = {
    对象: '要问的对象',
    时间: '时间范围',
    指标: '统计指标',
    筛选条件: '筛选条件',
    口径: '指标口径（销售额/数量）',
    操作审计源: '操作审计来源',
    实体确认: '实体确认',
    原词: '你说的词',
    猜测: '可能是指'
  }
  return labels[name] || name
}

function parseClarifyExamples(text) {
  if (!text || typeof text !== 'string') {
    return []
  }
  const found = []
  const block = text.match(/你可以这样补充，例如：(.+?)。/)
  if (block) {
    for (const part of block[1].split('；')) {
      const t = part.trim()
      if (t) found.push(t)
    }
  }
  for (const m of text.matchAll(/例：([^。；\n]+)/g)) {
    const t = m[1].trim()
    if (t && !found.includes(t)) found.push(t)
  }
  return found.slice(0, 3)
}

function useClarifyExample(ex) {
  const text = (ex || '').trim()
  if (!text || loading.value) return
  // Replace composer with the example only; do not auto-send.
  question.value = text
  nextTick(() => {
    const el = composerInput.value
    if (el && typeof el.focus === 'function') {
      el.focus()
    } else if (el?.$el && typeof el.$el.focus === 'function') {
      el.$el.focus()
    } else if (el?.textarea && typeof el.textarea.focus === 'function') {
      el.textarea.focus()
    }
  })
}
const routeSteps = computed(() => (Array.isArray(data.value?.route) ? data.value.route : []))
const failedTraceStep = computed(() => {
  const steps = data.value?.result?.trace?.steps
  if (!Array.isArray(steps)) {
    return ''
  }
  const failed = steps.find((step) => step && step.status === 'ERROR')
  return failed?.name || ''
})
const intercepted = computed(() => {
  if (!payload.value || payload.value.success !== false) {
    return false
  }
  return routeSteps.value.some((step) =>
    step?.status === 'REJECTED' && (step?.name === 'SQL' || step?.name === 'ReadOnlyQuestionGuard'))
})
const rejectionText = computed(() => {
  const message = payload.value?.message
  if (message != null && String(message).trim() !== '') {
    return String(message)
  }
  return answerText.value
})
const answerText = computed(() => {
  const answer = data.value?.answer
  if (answer != null && String(answer).trim() !== '') {
    return String(answer)
  }
  if (payload.value && payload.value.success === false && payload.value.message) {
    return payload.value.message
  }
  return '无'
})
const answerHtml = computed(() => formatAnswerHtml(answerText.value))

function sqlEvidenceTitle(block) {
  const tables = block?.tables || '-'
  const rows = block?.rowCount != null ? block.rowCount : 0
  let title = `SQL · 表 ${tables} · ${rows} 行`
  if (block?.executionTime != null) {
    title += ` · ${block.executionTime} ms`
  }
  return title
}

function escapeHtml(value) {
  return String(value ?? '')
    .replace(/&/g, '&amp;')
    .replace(/</g, '&lt;')
    .replace(/>/g, '&gt;')
    .replace(/"/g, '&quot;')
}

function inlineMd(text) {
  let s = escapeHtml(text)
  s = s.replace(/\*\*(.+?)\*\*/g, '<strong>$1</strong>')
  s = s.replace(/`([^`]+)`/g, '<code>$1</code>')
  return s
}

function isMdTableRow(line) {
  const t = String(line || '').trim()
  return t.startsWith('|') && t.includes('|', 1)
}

function isMdTableSep(line) {
  const t = String(line || '').trim()
  if (!t.startsWith('|')) return false
  const cells = t.split('|').slice(1, -1)
  if (!cells.length) return false
  return cells.every((c) => /^\s*:?-{3,}:?\s*$/.test(c))
}

function splitMdCells(line) {
  const t = String(line || '').trim().replace(/^\|/, '').replace(/\|$/, '')
  return t.split('|').map((c) => c.trim())
}

function renderMdTable(lines) {
  if (!lines.length) return ''
  const header = splitMdCells(lines[0])
  const bodyLines = lines.slice(2).filter((l) => isMdTableRow(l))
  const collapse = bodyLines.length > 6
  const rowsHtml = bodyLines.map((line) => {
    const cells = splitMdCells(line)
    const tds = header.map((_, i) => `<td>${inlineMd(cells[i] ?? '')}</td>`).join('')
    return `<tr>${tds}</tr>`
  }).join('')
  const ths = header.map((h) => `<th>${inlineMd(h)}</th>`).join('')
  const table = `<div class="md-table-wrap"><table class="md-table"><thead><tr>${ths}</tr></thead><tbody>${rowsHtml}</tbody></table></div>`
  if (!collapse) return table
  return `<details class="md-table-fold"><summary>表格（${bodyLines.length} 行）· 点击展开</summary>${table}</details>`
}

function formatAnswerHtml(text) {
  const raw = String(text ?? '')
  if (!raw.trim()) return '无'
  const lines = raw.replace(/\r\n/g, '\n').split('\n')
  const parts = []
  let i = 0
  while (i < lines.length) {
    const line = lines[i]
    if (isMdTableRow(line) && i + 1 < lines.length && isMdTableSep(lines[i + 1])) {
      const tableLines = []
      while (i < lines.length && (isMdTableRow(lines[i]) || (tableLines.length && isMdTableSep(lines[i])))) {
        tableLines.push(lines[i])
        i += 1
      }
      parts.push(renderMdTable(tableLines))
      continue
    }
    if (!String(line).trim()) {
      i += 1
      continue
    }
    // bullet list
    if (/^\s*[-*]\s+/.test(line)) {
      const items = []
      while (i < lines.length && /^\s*[-*]\s+/.test(lines[i])) {
        items.push(`<li>${inlineMd(lines[i].replace(/^\s*[-*]\s+/, ''))}</li>`)
        i += 1
      }
      parts.push(`<ul class="md-list">${items.join('')}</ul>`)
      continue
    }
    // numbered list
    if (/^\s*\d+[.)]\s+/.test(line)) {
      const items = []
      while (i < lines.length && /^\s*\d+[.)]\s+/.test(lines[i])) {
        items.push(`<li>${inlineMd(lines[i].replace(/^\s*\d+[.)]\s+/, ''))}</li>`)
        i += 1
      }
      parts.push(`<ol class="md-list">${items.join('')}</ol>`)
      continue
    }
    // heading-like **section**
    if (/^\*\*.+\*\*\s*$/.test(line.trim())) {
      parts.push(`<p class="md-heading">${inlineMd(line.trim())}</p>`)
      i += 1
      continue
    }
    if (/^\s*参考翻译\s*[:：]/.test(line)) {
      parts.push(`<p class="ref-translation">${inlineMd(line.trim())}</p>`)
      i += 1
      continue
    }
    const chunk = []
    while (
      i < lines.length &&
      String(lines[i]).trim() &&
      !(isMdTableRow(lines[i]) && i + 1 < lines.length && isMdTableSep(lines[i + 1])) &&
      !/^\s*[-*]\s+/.test(lines[i]) &&
      !/^\s*\d+[.)]\s+/.test(lines[i]) &&
      !/^\s*参考翻译\s*[:：]/.test(lines[i])
    ) {
      chunk.push(lines[i])
      i += 1
    }
    parts.push(`<p>${inlineMd(chunk.join(' '))}</p>`)
  }
  return parts.join('') || escapeHtml(raw)
}
const evidenceBlocks = computed(() => {
  const tools = Array.isArray(data.value?.toolResults) ? data.value.toolResults : []
  const blocks = tools.map(toEvidenceBlock).filter(Boolean)
  if (blocks.length > 0) {
    return blocks
  }
  const fallback = toEvidenceBlock({
    toolName: data.value?.intent === 'RAG' ? 'rag' : 'sql',
    data: data.value?.result
  })
  return fallback ? [fallback] : []
})
const hasRawDetails = computed(() => {
  return routeSteps.value.some((step) => argumentsText(step)) || Boolean(data.value?.result?.trace)
})

function toEvidenceBlock(tool) {
  const body = tool?.data
  if (!body || typeof body !== 'object') {
    return null
  }
  const name = String(tool.toolName || '').toLowerCase()
  if (name === 'sql' || typeof body.sql === 'string' || Array.isArray(body.rows)) {
    const rows = Array.isArray(body.rows) ? body.rows : []
    const tables = Array.isArray(body.linkedTables) && body.linkedTables.length
      ? body.linkedTables.join('、')
      : '-'
    const first = rows[0]
    return {
      kind: 'sql',
      sql: body.sql,
      tables,
      rowCount: body.rowCount ?? rows.length,
      error: body.error,
      rows,
      columns: first && typeof first === 'object' ? Object.keys(first) : [],
      executionTime: body.executionTime,
      chart: barSeries(rows, first && typeof first === 'object' ? Object.keys(first) : [])
    }
  }
  if (name === 'rag' || Array.isArray(body.sources)) {
    const sources = Array.isArray(body.sources) ? body.sources.filter((source) => source?.aboveThreshold) : []
    return {
      kind: 'rag',
      retrieval: body.retrieval || {},
      sources,
      elapsed: body.elapsedMs?.total ?? null
    }
  }
  return null
}

function barSeries(rows, columns) {
  if (!Array.isArray(rows) || rows.length < 2 || columns.length < 2) {
    return null
  }
  const numeric = columns.filter((column) => rows.every((row) => isFiniteNumber(row[column])))
  const labels = columns.filter((column) => !numeric.includes(column))
  if (numeric.length === 0 || labels.length === 0) {
    return null
  }
  const valueKey = numeric[0]
  const labelKey = labels[0]
  const points = rows.slice(0, 12).map((row) => ({
    label: String(row[labelKey] ?? ''),
    value: Number(row[valueKey])
  })).filter((point) => Number.isFinite(point.value))
  if (points.length < 2) {
    return null
  }
  const max = Math.max(...points.map((point) => Math.abs(point.value)))
  if (!(max > 0)) {
    return null
  }
  return {
    labelKey,
    valueKey,
    truncated: rows.length > 12,
    points: points.map((point) => ({
      ...point,
      width: Math.max(2, Math.round((Math.abs(point.value) / max) * 100)) + '%'
    }))
  }
}

function isFiniteNumber(value) {
  if (typeof value === 'number') {
    return Number.isFinite(value)
  }
  if (typeof value === 'string' && value.trim() !== '') {
    return Number.isFinite(Number(value))
  }
  return false
}

async function runScenario(text) {
  const q = (text || '').trim()
  if (!q || loading.value) return
  question.value = q
  await nextTick()
  // Focus composer then send via the same streaming submit path
  try {
    composerInput.value?.focus?.()
  } catch (_) { /* ignore */ }
  await submit()
}

function stepKey(step, index) {
  return (step?.name || 'step') + '-' + index
}

function mark(status) {
  if (status === 'SUCCESS') {
    return '✓'
  }
  if (status === 'SKIPPED') {
    return '⊘'
  }
  return '✕'
}

function tagType(status) {
  if (status === 'SUCCESS') {
    return 'success'
  }
  if (status === 'SKIPPED') {
    return 'warning'
  }
  if (status === 'REJECTED' || status === 'ERROR') {
    return 'danger'
  }
  return 'info'
}

function toolName(step) {
  const tool = step?.details?.tool
  if (tool == null || String(tool).trim() === '') {
    return ''
  }
  return String(tool)
}

function stepTitle(step) {
  const titles = {
    Question: '收到问题',
    'Tool Calling': '请求工具',
    'Tool Selection': '选定工具',
    'Tool Arguments': '核对参数',
    SQL: '查询数据库',
    RAG: '检索文档',
    'Entity Profile': '核对库内实体',
    'Final Answer': '形成答案',
    Clarification: '发现信息不足',
    ReadOnlyQuestionGuard: '写意图检查'
  }
  return titles[step?.name] || step?.name || '未命名步骤'
}

function stepAt(step) {
  const value = step?.details?.atMs
  return typeof value === 'number' ? value : null
}

function statusText(status) {
  const labels = {
    SUCCESS: '完成',
    REJECTED: '拒绝',
    ERROR: '失败',
    SKIPPED: '跳过',
    NEED_INPUT: '待补充'
  }
  return labels[status] || status || '未知'
}

function toolPhrase(step) {
  const name = toolName(step)
  if (name === 'sql') {
    return '数据库'
  }
  if (name === 'rag') {
    return '文档'
  }
  return ''
}

function argumentsText(step) {
  const value = step?.details?.arguments
  if (value == null || value === '') {
    return ''
  }
  return typeof value === 'string' ? value : JSON.stringify(value)
}

function isOhrSource(source) {
  return String(source?.documentName || '').toLowerCase().includes('ohr-bench')
}

function formatSimilarity(value) {
  if (typeof value !== 'number') {
    return '-'
  }
  return value.toFixed(4)
}

watch(catalog, () => {
  sessionId.value = crypto.randomUUID()
  turns.value = []
  thread.value = []
  pending.value = null
})

function newSession() {
  sessionId.value = crypto.randomUUID()
  turns.value = []
  thread.value = []
  pending.value = null
  question.value = ''
  lastUserText.value = ''
  payload.value = null
  submitted.value = false
  error.value = ''
}


function rejectAlertTitle(item) {
  const text = String(item?.rejectionText || '')
  // Schema-link / cannot-map failures are read-path problems — never imply a write.
  if (/没法把问题对应|无法从问题中定位|相关表或字段|NO_SCHEMA|UNKNOWN_FIELD/i.test(text)) {
    return '没法把问题对应到库里的表或字段'
  }
  // Explicit write / mutation rejects keep the safety wording.
  if (/数据库未被修改|只读|写意图|不允许修改|删除|清空|DROP|TRUNCATE|INSERT|UPDATE|ALTER|CREATE/i.test(text)) {
    return '请求未执行，数据库未被修改'
  }
  return '这次查询没有执行'
}

function isPayloadIntercepted(response) {
  if (!response || response.success !== false) return false
  const route = Array.isArray(response?.data?.route) ? response.data.route : []
  return route.some((step) =>
    step?.status === 'REJECTED' && (step?.name === 'SQL' || step?.name === 'ReadOnlyQuestionGuard'))
}

function rejectionFromPayload(response) {
  const message = response?.message
  if (message != null && String(message).trim() !== '') return String(message)
  const answer = response?.data?.answer
  if (answer != null && String(answer).trim() !== '') return String(answer)
  return '请求被拒绝'
}


function clarifySlots(clarification) {
  const slots = clarification?.slots
  if (!slots || typeof slots !== 'object') return []
  return Object.entries(slots)
    .filter(([, value]) => value != null && String(value).trim() !== '')
    .map(([name, value]) => ({ name, value: String(value) }))
}
function clarifyMissing(clarification) {
  const raw = Array.isArray(clarification?.missing) ? clarification.missing : []
  return raw.filter((name) => name && name !== '停止')
}

function buildThreadAnswer(questionText, response) {
  const data = response?.data ?? null
  const intercepted = isPayloadIntercepted(response)
  const tools = Array.isArray(data?.toolResults) ? data.toolResults : []
  let blocks = tools.map(toEvidenceBlock).filter(Boolean)
  if (!blocks.length) {
    const fallback = toEvidenceBlock({
      toolName: data?.intent === 'RAG' ? 'rag' : 'sql',
      data: data?.result
    })
    if (fallback) blocks = [fallback]
  }
  const answer = data?.answer
  const answerText = answer != null && String(answer).trim() !== ''
    ? String(answer)
    : (response?.success === false && response?.message ? response.message : '无')
  return {
    kind: 'answer',
    question: questionText,
    intent: data?.intent,
    intercepted,
    rejectionText: rejectionFromPayload(response),
    answerHtml: formatAnswerHtml(answerText),
    evidenceBlocks: blocks,
    routeSteps: Array.isArray(data?.route) ? data.route : [],
    payload: response
  }
}

/**
 * SSE 超时/断流后的恢复：先按 requestId 查询服务端状态，
 * 已完成 → 复用结果；仍在处理 → 轮询等待；明确未受理 → 才重新提交。
 */
async function resumeAfterAbort(body) {
  const requestId = body?.requestId
  if (!requestId) {
    return ask(body)
  }
  for (let attempt = 0; attempt < 5; attempt++) {
    const status = await askStatus(requestId)
    const code = status?.code
    if (code === 'NOT_FOUND') {
      streamStatus.value = '服务端未受理，正在重新提交…'
      return ask(body)
    }
    if (code === 'RUNNING') {
      streamStatus.value = `请求仍在处理中，稍候查询结果（${attempt + 1}）…`
      await new Promise((resolve) => setTimeout(resolve, 1200))
      continue
    }
    // 已完成（含带错误的结果），直接复用，避免工具重复执行、会话重复追加。
    return status
  }
  const err = new Error('请求仍在处理中，请稍后重新发送或点击示例再次查询。')
  err.stillRunning = true
  throw err
}

async function submit() {
  const text = question.value.trim()
  if (!text || loading.value) {
    return
  }
  lastUserText.value = text
  // 每次提交生成独立 requestId，供 SSE 超时/断流后按 requestId 查询状态复用结果（整改方案 §6.4）。
  const requestId = crypto.randomUUID()
  const body = pending.value
    ? {
        question: text,
        originalQuestion: pending.value.originalQuestion,
        clarificationQuestion: pending.value.clarificationQuestion,
        sessionId: sessionId.value,
        catalog: catalog.value,
        requestId
      }
    : { question: text, sessionId: sessionId.value, catalog: catalog.value, requestId }
  // Clear composer immediately so the next turn starts empty (chips still fill-in only).
  question.value = ''
  loading.value = true
  submitted.value = true
  error.value = ''
  // Keep prior thread bubbles; only clear the live payload used for streaming status.
  payload.value = null
  streamStatus.value = '连接流式接口…'
  streamSteps.value = []
  streamAnswer.value = ''

  const controller = new AbortController()
  streamAbort.value = controller
  const timeoutMs = 90000
  const timeoutId = setTimeout(() => controller.abort(), timeoutMs)

  try {
    let response
    let streamGotDone = false
    try {
      response = await askStream(body, {
        signal: controller.signal,
        onEvent(ev) {
          if (!ev || typeof ev !== 'object') return
          if (ev.type === 'step' && ev.message) {
            streamStatus.value = ev.message
            streamSteps.value = [...streamSteps.value, ev.message].slice(-8)
          } else if (ev.type === 'token') {
            const delta = ev.data?.delta ?? ev.message ?? ''
            if (delta) {
              streamAnswer.value += delta
              streamStatus.value = '正在输出回答…'
            }
          } else if (ev.type === 'done') {
            streamGotDone = true
            streamStatus.value = '整理结果…'
          }
        }
      })
    } catch (streamErr) {
      // Backend already recorded a turn if SSE emitted done — do not re-POST.
      if (streamGotDone) {
        console.warn('ask stream errored after done; not falling back', streamErr)
        if (!response) throw streamErr
      } else {
        const aborted = controller.signal.aborted || streamErr?.name === 'AbortError'
        console.warn('ask stream failed, falling back', streamErr)
        if (aborted) {
          streamStatus.value = '流式超时，按 requestId 查询服务端结果…'
          streamSteps.value = [...streamSteps.value, '流式超时，按 requestId 查询服务端结果…']
          response = await resumeAfterAbort(body)
        } else {
          streamStatus.value = '流式不可用，改用普通请求…'
          streamSteps.value = [...streamSteps.value, '流式不可用，改用普通请求…']
          response = await ask(body)
        }
      }
    }
    payload.value = response && typeof response === 'object' ? response : null
    if (payload.value?.data?.sessionId) {
      sessionId.value = payload.value.data.sessionId
    }
    if (Array.isArray(payload.value?.data?.turns)) {
      turns.value = payload.value.data.turns
    }
    const clarification = payload.value?.data?.clarification
    if (clarification?.clarificationQuestion) {
      pending.value = clarification
      error.value = ''
      const keptTurns = Array.isArray(payload.value?.data?.turns) ? payload.value.data.turns : turns.value
      const keptSession = payload.value?.data?.sessionId || sessionId.value
      turns.value = keptTurns
      if (keptSession) sessionId.value = keptSession
      thread.value = [
        ...thread.value,
        {
          kind: 'clarify',
          question: clarification.originalQuestion || text,
          clarification
        }
      ]
      payload.value = null
      await nextTick()
      scrollEl.value?.scrollTo?.({ top: scrollEl.value.scrollHeight, behavior: 'smooth' })
      return
    }
    pending.value = null
    if (!payload.value || payload.value.data == null) {
      error.value = payload.value?.message || '后端没有返回问答结果'
      thread.value = [...thread.value, { kind: 'error', question: text, error: error.value }]
    } else if (payload.value.success === false && !isPayloadIntercepted(payload.value)) {
      error.value = payload.value.message || payload.value.data?.answer || '问答失败'
      thread.value = [...thread.value, { kind: 'error', question: text, error: error.value }]
    } else {
      // success or rejected-but-shown (intercepted) — keep in thread
      thread.value = [...thread.value, buildThreadAnswer(text, payload.value)]
      error.value = ''
    }
    await nextTick()
    scrollEl.value?.scrollTo?.({ top: scrollEl.value.scrollHeight, behavior: 'smooth' })
  } catch (e) {
    if (e?.stillRunning) {
      error.value = e.message
    } else {
      error.value = '无法调用智能问答接口，请确认 Spring Boot 已启动。'
    }
    thread.value = [...thread.value, { kind: 'error', question: text, error: error.value }]
  } finally {
    clearTimeout(timeoutId)
    if (streamAbort.value === controller) {
      streamAbort.value = null
    }
    loading.value = false
    streamStatus.value = ''
  }
}
</script>

<style scoped>
.ask-chat {
  display: flex;
  flex-direction: column;
  flex: 1;
  min-height: 0;
  min-width: 0;
  width: 100%;
  max-width: var(--mda-chat-max);
  margin: 0 auto;
}

.chat-scroll {
  position: relative;
  z-index: 0;
  flex: 1;
  min-height: 0;
  min-width: 0;
  overflow-x: hidden;
  overflow-y: auto;
  padding: calc(var(--mda-space) * 2) calc(var(--mda-space) * 1) calc(var(--mda-space) * 4);
}

.empty-hero {
  display: flex;
  flex-direction: column;
  align-items: stretch;
  gap: calc(var(--mda-space) * 2.5);
  padding: calc(var(--mda-space) * 4) calc(var(--mda-space) * 2) calc(var(--mda-space) * 2);
  text-align: center;
}

.empty-title {
  margin: 0;
  font-size: 1.45rem;
  font-weight: 750;
  letter-spacing: -0.03em;
}

.empty-sub {
  margin: 0 auto;
  max-width: 28rem;
  color: var(--mda-text-secondary);
  font-size: 13.5px;
}

.session-hint { margin: 0 auto; font-size: 11.5px; max-width: 28rem; }

.chip-grid {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: calc(var(--mda-space) * 2);
  margin: calc(var(--mda-space) * 1) auto 0;
  width: 100%;
  max-width: 640px;
}

.samples-fold {
  margin: calc(var(--mda-space) * 1) auto 0;
  width: 100%;
  max-width: 640px;
  text-align: left;
}

.samples-fold :deep(.el-collapse-item__header) {
  justify-content: center;
  color: var(--mda-text-muted);
  font-size: 12.5px;
  height: 36px;
  border: none;
  background: transparent;
}

.samples-fold :deep(.el-collapse-item__wrap) {
  border: none;
  background: transparent;
}

.chip {
  display: flex;
  flex-direction: column;
  align-items: flex-start;
  gap: 2px;
  min-height: var(--mda-touch);
  padding: calc(var(--mda-space) * 2.5) calc(var(--mda-space) * 3);
  border: 1px solid var(--mda-border);
  border-radius: 12px;
  background: var(--mda-bg-elevated);
  color: var(--mda-text);
  font: inherit;
  cursor: pointer;
  box-shadow: var(--mda-shadow-sm);
  transition: border-color var(--mda-ease), box-shadow var(--mda-ease), transform var(--mda-ease);
  text-align: left;
}

.chip:hover:not(:disabled) {
  border-color: var(--mda-primary);
  box-shadow: var(--mda-shadow);
  transform: translateY(-1px);
}

.chip:disabled { opacity: 0.55; cursor: not-allowed; }
.chip-title { font-weight: 700; font-size: 13px; }
.chip-note { font-size: 11px; color: var(--mda-text-muted); }

.msg-stack, .msg { display: flex; flex-direction: column; gap: calc(var(--mda-space) * 2); margin-bottom: calc(var(--mda-space) * 3); min-width: 0; }
.msg.user { align-items: flex-end; }
.msg.assistant { align-items: flex-start; }

.bubble {
  max-width: min(100%, 640px);
  min-width: 0;
  padding: calc(var(--mda-space) * 3) calc(var(--mda-space) * 3.5);
  border-radius: var(--mda-radius-lg);
  line-height: 1.55;
  word-break: break-word;
}

.msg.user .bubble {
  background: var(--mda-primary-bubble);
  color: var(--mda-text);
  border-bottom-right-radius: 6px;
}

.msg.assistant .bubble {
  background: var(--mda-bg-elevated);
  border: 1px solid var(--mda-border);
  box-shadow: var(--mda-shadow-sm);
  border-bottom-left-radius: 6px;
}

.bubble-label {
  display: flex;
  align-items: center;
  gap: 8px;
  margin: 0 0 8px;
  font-size: 12px;
  font-weight: 650;
  color: var(--mda-text-muted);
}

.pill {
  padding: 1px 8px;
  border-radius: 999px;
  background: var(--mda-primary-soft);
  color: var(--mda-primary);
  font-size: 10px;
  font-weight: 700;
}

.answer {
  margin: 0;
  font-size: 15.5px;
  white-space: pre-wrap;
}

.answer-md {
  white-space: normal;
}

.answer-md > p,
.answer-md > ul,
.answer-md > ol,
.answer-md > details,
.answer-md > .md-table-wrap {
  margin: 0 0 10px;
}

.answer-md > :last-child {
  margin-bottom: 0;
}

.answer-md .md-heading {
  margin: 12px 0 6px;
  font-weight: 700;
}

.answer-md .ref-translation {
  margin-top: 4px;
  padding: 8px 10px;
  border-left: 3px solid var(--mda-primary);
  background: var(--mda-primary-soft);
  color: var(--mda-text-secondary);
  font-size: 14px;
  border-radius: 0 8px 8px 0;
}

.answer-md .md-list {
  padding-left: 1.25em;
}

.answer-md code {
  padding: 1px 6px;
  border-radius: 6px;
  background: var(--mda-bg-muted);
  font-family: ui-monospace, SFMono-Regular, Menlo, Consolas, monospace;
  font-size: 0.9em;
}

.md-table-wrap {
  overflow-x: auto;
  border: 1px solid var(--mda-border);
  border-radius: var(--mda-radius-sm);
}

.md-table {
  width: 100%;
  border-collapse: collapse;
  font-size: 13px;
}

.md-table th,
.md-table td {
  padding: 8px 10px;
  border-bottom: 1px solid var(--mda-border);
  text-align: left;
  vertical-align: top;
}

.md-table th {
  background: var(--mda-bg-soft);
  color: var(--mda-text-secondary);
  font-weight: 650;
}

.md-table tr:last-child td {
  border-bottom: 0;
}

.md-table-fold {
  border: 1px solid var(--mda-border);
  border-radius: var(--mda-radius-sm);
  padding: 6px 10px;
  background: var(--mda-bg-soft);
}

.md-table-fold > summary {
  cursor: pointer;
  color: var(--mda-text-muted);
  font-size: 12.5px;
  font-weight: 650;
  user-select: none;
}

.md-table-fold[open] > summary {
  margin-bottom: 8px;
}

.md-table-fold .md-table-wrap {
  border: 0;
}

.evidence-fold {
  border: none;
}

.evidence-fold :deep(.el-collapse-item__header) {
  height: auto;
  min-height: 36px;
  line-height: 1.4;
  padding: 6px 0;
  color: var(--mda-text-muted);
  font-size: 12.5px;
  font-weight: 650;
  border: none;
  background: transparent;
}

.evidence-fold :deep(.el-collapse-item__wrap) {
  border: none;
  background: transparent;
}

.evidence-fold :deep(.el-collapse-item__content) {
  padding: 4px 0 2px;
}

.evidence-fold .code {
  margin-top: 0;
}

.slot-row {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 6px;
  margin-top: 10px !important;
}
.slot-label { font-size: 12px; color: var(--mda-text-muted); }

.history-strip {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
  margin-bottom: calc(var(--mda-space) * 3);
}
.hist-pill {
  max-width: 100%;
  padding: 6px 10px;
  border-radius: 999px;
  background: var(--mda-bg-muted);
  color: var(--mda-text-secondary);
  font-size: 12px;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}


.stream-status {
  display: flex;
  align-items: center;
  gap: 8px;
  margin-bottom: 6px;
}
.stream-steps {
  margin: 0 0 8px;
  padding-left: 18px;
  color: var(--mda-text-muted);
  font-size: 12px;
  line-height: 1.5;
}
.stream-steps .current {
  color: var(--mda-primary);
  font-weight: 600;
}
.stream-answer {
  margin: 8px 0 0;
  white-space: pre-wrap;
  word-break: break-word;
}
.cursor {
  display: inline-block;
  width: 2px;
  height: 1em;
  margin-left: 2px;
  vertical-align: text-bottom;
  background: var(--mda-primary);
  animation: blink 1s step-end infinite;
}
@keyframes blink {
  50% { opacity: 0; }
}
@media (prefers-reduced-motion: reduce) {
  .cursor { animation: none; }
}

.loading-bubble {
  display: inline-flex;
  align-items: center;
  gap: 8px;
  color: var(--mda-text-muted);
}
.dot {
  width: 6px; height: 6px; border-radius: 50%;
  background: var(--mda-primary);
  animation: pulse 1s ease infinite;
}
.dot:nth-child(2) { animation-delay: 0.15s; }
.dot:nth-child(3) { animation-delay: 0.3s; }
@keyframes pulse {
  0%, 100% { opacity: 0.3; transform: translateY(0); }
  50% { opacity: 1; transform: translateY(-2px); }
}

.block-alert { margin: 0 0 12px; width: 100%; }

.evidence-bubble { width: min(100%, 640px); }
.table-card {
  margin-top: 10px;
  border: 1px solid var(--mda-border);
  border-radius: var(--mda-radius);
  overflow: hidden;
}

.cite {
  margin: 0 0 10px;
  padding: 10px 12px;
  background: var(--mda-bg-soft);
  border: 1px solid var(--mda-border);
  border-radius: var(--mda-radius-sm);
}
.cite-title { margin: 0 0 4px; }
.content { margin: 6px 0 0; white-space: pre-wrap; }

.timeline { list-style: none; margin: 0; padding: 0; }
.timeline li {
  display: flex; flex-wrap: wrap; align-items: center; gap: 8px;
  padding: 8px 0; border-bottom: 1px solid var(--mda-border);
}
.timeline li:last-child { border-bottom: 0; }
.mark { width: 1em; font-weight: 800; }
.name { font-weight: 650; }
.chip-mini {
  padding: 1px 8px; border-radius: 999px;
  background: var(--mda-bg-muted); font-size: 11px; color: var(--mda-text-secondary);
}
.SUCCESS { color: var(--mda-success); }
.REJECTED, .ERROR { color: var(--mda-danger); }
.SKIPPED { color: var(--mda-warning); }

.bars { margin: 8px 0; }
.bar-row {
  display: grid;
  grid-template-columns: 6em 1fr 3.5em;
  gap: 8px; align-items: center; margin: 4px 0; font-size: 12px;
}
.bar-track { height: 8px; background: var(--mda-bg-muted); border-radius: 999px; overflow: hidden; }
.bar-fill {
  display: block; height: 100%;
  background: linear-gradient(90deg, var(--mda-primary), #8b5cf6);
  border-radius: inherit;
}

.composer-dock {
  position: relative;
  z-index: 100;
  flex-shrink: 0;
  pointer-events: auto;
  padding: calc(var(--mda-space) * 2) 0;
  padding-bottom: max(calc(var(--mda-space) * 3), env(safe-area-inset-bottom));
  background: linear-gradient(180deg, transparent, var(--mda-bg) 28%);
}

.composer-card,
.composer-bottom,
.composer-input,
.send-btn {
  pointer-events: auto;
}

.composer-card {
  display: flex;
  flex-direction: column;
  gap: calc(var(--mda-space) * 2);
  padding: calc(var(--mda-space) * 3);
  background: var(--mda-bg-elevated);
  border: 1px solid var(--mda-border-strong);
  border-radius: var(--mda-radius-lg);
  box-shadow: var(--mda-shadow);
}

.composer-top {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
}
.catalog { width: 160px; }

.composer-input :deep(.el-textarea__inner) {
  box-shadow: none !important;
  background: transparent !important;
  color: var(--mda-text) !important;
  padding: calc(var(--mda-space) * 1) calc(var(--mda-space) * 2);
  font-size: 15px;
  min-height: 64px;
}

.composer-bottom {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
}
.tip { font-size: 12px; }
.send-btn {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  gap: 8px;
  min-width: var(--mda-touch);
  min-height: var(--mda-touch);
  padding: 0 18px;
  border: 0;
  border-radius: 999px;
  background: var(--mda-primary);
  color: #fff;
  font: inherit;
  font-weight: 650;
  cursor: pointer;
  box-shadow: 0 4px 14px rgba(91, 108, 255, 0.35);
  transition: opacity var(--mda-ease), transform var(--mda-ease), box-shadow var(--mda-ease);
}
.send-btn:hover:not(:disabled) {
  transform: translateY(-1px);
  box-shadow: 0 6px 18px rgba(91, 108, 255, 0.42);
}
.send-btn:disabled {
  opacity: 0.55;
  cursor: not-allowed;
  box-shadow: none;
}
.send-spin {
  width: 14px;
  height: 14px;
  border: 2px solid rgba(255, 255, 255, 0.35);
  border-top-color: #fff;
  border-radius: 50%;
  animation: send-spin 0.8s linear infinite;
}
@keyframes send-spin {
  to { transform: rotate(360deg); }
}
@media (prefers-reduced-motion: reduce) {
  .send-spin { animation: none; }
}

.step { padding: 8px 0; border-bottom: 1px solid var(--mda-border); }
.step:last-child { border-bottom: 0; }

@media (max-width: 900px) {
  .chip-grid { grid-template-columns: repeat(2, minmax(0, 1fr)); }
}
@media (max-width: 767px) {
  .empty-title { font-size: 1.25rem; }
  .chip-grid { grid-template-columns: 1fr 1fr; }
  .bubble { max-width: 100%; }
  .composer-card { border-radius: 14px; }
}
</style>
