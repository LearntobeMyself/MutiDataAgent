<template>
  <div class="page-shell docs-page">
    <header class="page-hero">
      <div class="hero-copy">
        <p class="hero-title">上传文档到向量库</p>
        <p class="hero-sub">支持 PDF、PNG、JPEG、DOCX。旧版 .doc 暂不可入库。内容 SHA256 相同会跳过重复；同名不同内容会覆盖旧块。</p>
      </div>
    </header>

    <div class="stat-grid">
      <div class="stat-card">
        <span class="stat-label">文件数</span>
        <span class="stat-value">{{ summary.files }}</span>
        <span class="stat-note">已入库文件</span>
      </div>
      <div class="stat-card">
        <span class="stat-label">总块数</span>
        <span class="stat-value">{{ summary.chunks }}</span>
        <span class="stat-note">向量片段合计</span>
      </div>
      <div class="stat-card">
        <span class="stat-label">页码合计</span>
        <span class="stat-value">{{ summary.pages }}</span>
        <span class="stat-note">各文件最高页码之和</span>
      </div>
    </div>

    <section class="surface upload-zone">
      <div class="upload-copy">
        <p class="panel-title">选择文件</p>
        <p class="hint">拖拽或点击选择单个文件，再点「上传并入库」。大文件或扫描件可能需要数十秒，界面会显示已等待时间；超过约 3 分钟会自动取消并提示。</p>
      </div>
      <el-upload
        class="uploader"
        drag
        :auto-upload="false"
        :limit="1"
        accept=".pdf,.png,.jpg,.jpeg,.doc,.docx"
        :on-change="onFile"
        :on-remove="onRemove"
        :file-list="fileList"
      >
        <div class="upload-inner">
          <p class="upload-title">{{ file ? file.name : '将文件拖到此处，或点击选择' }}</p>
          <p class="hint">PDF / PNG / JPEG / DOCX</p>
        </div>
      </el-upload>
      <div class="actions">
        <el-button type="primary" :loading="loading" :disabled="!file" @click="submit">上传并入库</el-button>
        <el-button v-if="loading" @click="cancelUpload">取消</el-button>
      </div>
      <p v-if="loading" class="hint wait-hint">正在解析 / 向量化 / 入库，已等待 {{ waitSeconds }} 秒…</p>
      <el-alert
        v-if="flash"
        :title="flash.title"
        :type="flash.type"
        show-icon
        :closable="true"
        class="flash"
        @close="flash = null"
      />
      <p v-if="error" class="error">{{ error }}</p>
      <el-descriptions v-if="result" :column="2" border size="small" class="result-box">
        <el-descriptions-item label="文件名">{{ result.documentName || '-' }}</el-descriptions-item>
        <el-descriptions-item label="处理状态">
          <el-tag :type="statusTagType(result.status)" size="small" effect="plain">{{ statusLabel(result.status) }}</el-tag>
        </el-descriptions-item>
        <el-descriptions-item label="页数">{{ result.pageCount ?? '-' }}</el-descriptions-item>
        <el-descriptions-item label="Chunk 数量">{{ result.chunkCount ?? '-' }}</el-descriptions-item>
        <el-descriptions-item label="Embedding 数量">{{ result.embeddingCount ?? '-' }}</el-descriptions-item>
        <el-descriptions-item label="处理耗时">{{ result.elapsedTime ?? result.totalMs ?? '-' }} ms</el-descriptions-item>
        <el-descriptions-item v-if="result.parseMs != null" label="解析">{{ result.parseMs }} ms</el-descriptions-item>
        <el-descriptions-item v-if="result.embeddingMs != null" label="向量化">{{ result.embeddingMs }} ms</el-descriptions-item>
        <el-descriptions-item v-if="result.error" label="错误信息" :span="2">{{ result.error }}</el-descriptions-item>
      </el-descriptions>
    </section>

    <section class="surface list-zone">
      <div class="list-head">
        <div>
          <p class="panel-title">已入库</p>
          <p class="hint">列表来自当前向量库，演示文档和许可文档都在里面。</p>
        </div>
        <el-button text type="primary" :loading="listLoading" @click="loadList">刷新列表</el-button>
      </div>
      <p v-if="listError" class="error">{{ listError }}</p>
      <p v-else-if="documents.length === 0" class="hint">还没有入库文档。</p>
      <template v-else>
        <el-table :data="pagedDocuments" border data-testid="document-list" size="small" class="docs-table">
          <el-table-column prop="documentName" label="文件名" min-width="200" show-overflow-tooltip header-align="center" />
          <el-table-column prop="pageCount" label="最高页码" min-width="110" width="130" align="center" header-align="center" />
          <el-table-column prop="chunkCount" label="块数" min-width="90" width="110" align="center" header-align="center" />
          <el-table-column label="操作" min-width="90" width="120" align="center" header-align="center">
            <template #default="{ row }">
              <el-button
                text
                type="danger"
                size="small"
                :loading="deletingId === row.documentId"
                @click="confirmDelete(row)"
              >删除</el-button>
            </template>
          </el-table-column>
        </el-table>
        <div class="pager">
          <el-pagination
            v-model:current-page="page"
            v-model:page-size="pageSize"
            :total="documents.length"
            :page-sizes="[10, 20, 50]"
            layout="total, sizes, prev, pager, next"
            background
            small
          />
        </div>
      </template>
    </section>
  </div>
</template>

<script setup>
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { deleteDocument, listDocuments, uploadDocument } from '../api/documents'

const file = ref(null)
const fileList = ref([])
const loading = ref(false)
const listLoading = ref(false)
const error = ref('')
const result = ref(null)
const documents = ref([])
const listError = ref('')
const flash = ref(null)
const page = ref(1)
const pageSize = ref(10)
const waitSeconds = ref(0)
const deletingId = ref('')
let waitTimer = null
let uploadAbort = null

const summary = computed(() => {
  const files = documents.value.length
  const chunks = documents.value.reduce((sum, d) => sum + (Number(d.chunkCount) || 0), 0)
  const pages = documents.value.reduce((sum, d) => sum + (Number(d.pageCount) || 0), 0)
  return { files, chunks, pages }
})

const pagedDocuments = computed(() => {
  const start = (page.value - 1) * pageSize.value
  return documents.value.slice(start, start + pageSize.value)
})

watch([() => documents.value.length, pageSize], () => {
  const maxPage = Math.max(1, Math.ceil(documents.value.length / pageSize.value) || 1)
  if (page.value > maxPage) page.value = maxPage
})

onMounted(loadList)
onBeforeUnmount(() => {
  stopWaitTimer()
  if (uploadAbort) uploadAbort.abort()
})

function startWaitTimer() {
  waitSeconds.value = 0
  stopWaitTimer()
  waitTimer = setInterval(() => {
    waitSeconds.value += 1
  }, 1000)
}

function stopWaitTimer() {
  if (waitTimer) {
    clearInterval(waitTimer)
    waitTimer = null
  }
}

async function loadList() {
  listError.value = ''
  listLoading.value = true
  try {
    const payload = await listDocuments()
    documents.value = Array.isArray(payload.data) ? payload.data : []
    if (!payload.success) {
      listError.value = payload.message || '无法读取已入库文档'
    }
  } catch {
    listError.value = '无法读取已入库文档'
  } finally {
    listLoading.value = false
  }
}

function onFile(uploadFile, uploadFiles) {
  file.value = uploadFile?.raw || null
  fileList.value = uploadFiles.slice(-1)
  error.value = ''
  result.value = null
  flash.value = null
}

function onRemove() {
  file.value = null
  fileList.value = []
}

function statusLabel(status) {
  if (status === 'ALREADY_STORED') return '内容相同，已跳过'
  if (status === 'STORED' || status === 'OK' || status === 'SUCCESS') return '已入库'
  return status || '-'
}

function statusTagType(status) {
  if (status === 'ALREADY_STORED') return 'warning'
  if (status === 'STORED' || status === 'OK' || status === 'SUCCESS') return 'success'
  return 'info'
}

function cancelUpload() {
  if (uploadAbort) {
    uploadAbort.abort()
  }
}

async function confirmDelete(row) {
  const name = row.documentName || row.documentId
  try {
    await ElMessageBox.confirm(
      `确定从向量库删除「${name}」吗？此操作不可恢复。`,
      '删除文档',
      { type: 'warning', confirmButtonText: '删除', cancelButtonText: '取消' }
    )
  } catch {
    return
  }
  deletingId.value = row.documentId
  try {
    const payload = await deleteDocument(row.documentId)
    if (!payload.success) {
      ElMessage.error(payload.message || '删除失败')
      return
    }
    ElMessage.success('已删除')
    await loadList()
  } catch {
    ElMessage.error('无法调用删除接口')
  } finally {
    deletingId.value = ''
  }
}

async function submit() {
  if (!file.value) {
    return
  }
  const name = file.value.name.toLowerCase()
  if (name.endsWith('.doc') && !name.endsWith('.docx')) {
    error.value = '旧版 .doc 还不能入库'
    result.value = null
    return
  }
  loading.value = true
  error.value = ''
  result.value = null
  flash.value = null
  uploadAbort = new AbortController()
  startWaitTimer()
  try {
    const payload = await uploadDocument(file.value, { signal: uploadAbort.signal })
    result.value = payload.data
    await loadList()
    const status = payload.data?.status
    if (status === 'ALREADY_STORED') {
      const msg = '内容相同，已跳过重复入库'
      flash.value = { type: 'warning', title: msg }
      ElMessage.warning(msg)
    } else if (!payload.success) {
      error.value = payload.message || payload.data?.error || '入库失败'
    } else {
      flash.value = { type: 'success', title: '入库成功' }
      ElMessage.success('入库成功')
    }
  } catch (e) {
    error.value = e?.message || '无法调用文档入库接口，请确认 Spring Boot 与 FastAPI 已启动。'
  } finally {
    stopWaitTimer()
    uploadAbort = null
    loading.value = false
  }
}
</script>

<style scoped>
.upload-zone {
  display: flex;
  flex-direction: column;
  gap: 12px;
}

.upload-copy .hint { margin: 4px 0 0; }
.wait-hint { margin: 0; color: var(--mda-muted, #666); }

.uploader :deep(.el-upload) { width: 100%; }
.uploader :deep(.el-upload-dragger) {
  width: 100%;
  padding: 28px 16px;
  background: var(--mda-bg-soft);
  border-radius: var(--mda-radius);
  border-color: var(--mda-border);
}

.upload-inner { text-align: center; }
.upload-title {
  margin: 0 0 4px;
  font-weight: 650;
  color: var(--mda-text);
}

.actions { display: flex; gap: 8px; }
.flash { margin: 0; }
.result-box { margin-top: 4px; }

.list-head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 12px;
  margin-bottom: 12px;
}

.list-zone .hint { margin: 4px 0 0; }

.pager {
  display: flex;
  justify-content: flex-end;
  margin-top: 12px;
}

.docs-table {
  width: 100%;
}

.docs-table :deep(.el-table__header th.el-table__cell) {
  font-weight: 600;
  letter-spacing: 0.02em;
}

.docs-table :deep(.el-table__cell) {
  padding: 10px 14px;
}

.docs-table :deep(.el-table__body .el-table__cell .cell) {
  line-height: 1.45;
}

.docs-table :deep(.el-button.is-text) {
  margin: 0 auto;
  padding: 4px 10px;
}
</style>
