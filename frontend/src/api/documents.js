import { authHeaders } from './auth'
import { readApi } from './http'

/** Client-side ceiling for sync ingest (parse + embed + store). */
export const UPLOAD_TIMEOUT_MS = 180000

export async function listDocuments() {
  const response = await fetch('/api/documents', { headers: authHeaders() })
  return readApi(response)
}

export async function deleteDocument(documentId) {
  const response = await fetch('/api/documents/' + encodeURIComponent(documentId), {
    method: 'DELETE',
    headers: authHeaders()
  })
  return readApi(response)
}

export async function uploadDocument(file, { signal, timeoutMs = UPLOAD_TIMEOUT_MS } = {}) {
  const body = new FormData()
  body.append('file', file)
  const controller = new AbortController()
  const onAbort = () => controller.abort()
  if (signal) {
    if (signal.aborted) {
      controller.abort()
    } else {
      signal.addEventListener('abort', onAbort, { once: true })
    }
  }
  const timer = timeoutMs > 0
    ? setTimeout(() => controller.abort('timeout'), timeoutMs)
    : null
  try {
    const response = await fetch('/api/documents', {
      method: 'POST',
      headers: authHeaders(),
      body,
      signal: controller.signal
    })
    return await readApi(response)
  } catch (err) {
    if (controller.signal.aborted) {
      const reason = controller.signal.reason
      if (reason === 'timeout' || (err && err.name === 'AbortError' && !(signal && signal.aborted))) {
        const seconds = Math.round(timeoutMs / 1000)
        throw new Error('文档入库超时（超过 ' + seconds + ' 秒）。大文件或扫描件 OCR 较慢，请缩小文件后重试，或稍后再试。')
      }
      throw new Error('已取消上传')
    }
    throw err
  } finally {
    if (timer) clearTimeout(timer)
    if (signal) signal.removeEventListener('abort', onAbort)
  }
}
