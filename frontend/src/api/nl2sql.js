import { authHeaders } from './auth'
import { readApi } from './http'

export async function askNl2Sql(body) {
  const payload = typeof body === 'string' ? { question: body } : body
  const response = await fetch('/api/nl2sql', {
    method: 'POST',
    headers: authHeaders({ 'Content-Type': 'application/json' }),
    body: JSON.stringify(payload)
  })
  return readApi(response)
}
