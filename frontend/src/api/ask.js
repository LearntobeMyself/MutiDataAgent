import { authHeaders, notifyUnauthorized } from './auth'
import { readApi } from './http'

export async function ask(body) {
  const payload = typeof body === 'string' ? { question: body } : body
  const response = await fetch('/api/ask', {
    method: 'POST',
    headers: authHeaders({ 'Content-Type': 'application/json' }),
    body: JSON.stringify(payload)
  })
  return readApi(response)
}

/**
 * 按 requestId 查询处理状态（整改方案 §6.4）。
 * 返回 ApiResponse：DONE 带 data、RUNNING / NOT_FOUND 带 code 区分语义。
 */
export async function askStatus(requestId) {
  const response = await fetch('/api/ask/status/' + encodeURIComponent(requestId), {
    method: 'GET',
    headers: authHeaders()
  })
  return readApi(response)
}

/**
 * SSE ask. Calls onEvent({ type, message, data, ts }) for step/token/done/error.
 * Resolves with the final ApiResponse-shaped object from the `done` event.
 * Throws if the stream cannot start (caller should fall back to ask()).
 */
export async function askStream(body, { onEvent, signal } = {}) {
  const payload = typeof body === 'string' ? { question: body } : body
  const response = await fetch('/api/ask/stream', {
    method: 'POST',
    headers: authHeaders({
      'Content-Type': 'application/json',
      Accept: 'text/event-stream'
    }),
    body: JSON.stringify(payload),
    signal
  })

  if (response.status === 401) {
    notifyUnauthorized()
  }
  const contentType = response.headers.get('content-type') || ''
  if (!response.ok || !contentType.includes('text/event-stream')) {
    const err = new Error('stream unavailable: ' + response.status)
    err.status = response.status
    err.contentType = contentType
    throw err
  }

  if (!response.body || typeof response.body.getReader !== 'function') {
    throw new Error('stream body missing')
  }

  const reader = response.body.getReader()
  const decoder = new TextDecoder('utf-8')
  let buffer = ''
  let finalPayload = null
  let eventName = 'message'

  const dispatch = (rawData) => {
    if (!rawData) return
    let parsed
    try {
      parsed = JSON.parse(rawData)
    } catch {
      parsed = { type: eventName || 'message', message: rawData, data: {} }
    }
    if (typeof onEvent === 'function') {
      onEvent(parsed)
    }
    if (parsed.type === 'done') {
      finalPayload = {
        success: parsed.data?.success !== false,
        code: parsed.data?.code,
        message: parsed.data?.message || parsed.message || 'ok',
        data: parsed.data?.data ?? null
      }
    }
    if (parsed.type === 'error') {
      const err = new Error(parsed.message || 'stream error')
      err.streamError = true
      throw err
    }
  }

  while (true) {
    const { done, value } = await reader.read()
    if (done) break
    buffer += decoder.decode(value, { stream: true })
    buffer = buffer.replace(/\r\n/g, '\n')
    let sep
    while ((sep = buffer.indexOf('\n\n')) >= 0) {
      const block = buffer.slice(0, sep)
      buffer = buffer.slice(sep + 2)
      eventName = 'message'
      let dataLines = []
      for (const line of block.split('\n')) {
        if (line.startsWith('event:')) {
          eventName = line.slice(6).trim()
        } else if (line.startsWith('data:')) {
          dataLines.push(line.slice(5).trimStart())
        }
      }
      if (dataLines.length) {
        dispatch(dataLines.join('\n'))
      }
    }
    // done 已经拿到最终结果。不要再等连接关闭，否则安全过滤器的异步收尾会把页面停在「整理结果」。
    if (finalPayload != null) {
      break
    }
  }
  try {
    await reader.cancel()
  } catch {
    // 连接可能已经结束
  }

  if (finalPayload == null) {
    throw new Error('stream ended without done event')
  }
  return finalPayload
}
