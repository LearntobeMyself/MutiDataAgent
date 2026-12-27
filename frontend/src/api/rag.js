import { authHeaders } from './auth'
import { readApi } from './http'

export async function askRag(question) {
  const response = await fetch('/api/rag/ask', {
    method: 'POST',
    headers: authHeaders({ 'Content-Type': 'application/json' }),
    body: JSON.stringify({ question })
  })
  return readApi(response)
}
