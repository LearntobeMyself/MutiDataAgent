import { authHeaders } from './auth'
import { readApi } from './http'

export async function fetchLlmSettings() {
  const response = await fetch('/api/llm/settings', {
    headers: authHeaders()
  })
  return readApi(response)
}

export async function saveLlmSettings(body) {
  const response = await fetch('/api/llm/settings', {
    method: 'PUT',
    headers: authHeaders({ 'Content-Type': 'application/json' }),
    body: JSON.stringify(body)
  })
  return readApi(response)
}
