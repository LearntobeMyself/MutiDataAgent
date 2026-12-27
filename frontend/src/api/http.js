import { notifyUnauthorized } from './auth'

export async function readApi(response) {
  if (response.status === 401) {
    notifyUnauthorized()
  }
  let payload = null
  try {
    payload = await response.json()
  } catch {
    payload = null
  }
  if (payload && typeof payload === 'object') {
    return payload
  }
  throw new Error('request failed: ' + response.status)
}