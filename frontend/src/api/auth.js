const STORAGE_KEY = 'mda-api-token'

const tokenListeners = new Set()
const unauthorizedListeners = new Set()

export function currentToken() {
  return sessionStorage.getItem(STORAGE_KEY) || ''
}

export function rememberToken(token) {
  const value = (token || '').trim()
  if (value) {
    sessionStorage.setItem(STORAGE_KEY, value)
  } else {
    sessionStorage.removeItem(STORAGE_KEY)
  }
  tokenListeners.forEach((cb) => cb(value))
}

export function authHeaders(extra = {}) {
  const headers = { ...extra }
  const token = currentToken()
  if (token) {
    headers.Authorization = 'Bearer ' + token
  }
  return headers
}

/** 令牌变化（保存/清除）时通知 UI 刷新状态。返回取消订阅函数。 */
export function onTokenChange(cb) {
  tokenListeners.add(cb)
  return () => tokenListeners.delete(cb)
}

/** 某个接口返回 401 时通知 UI 引导输入令牌。返回取消订阅函数。 */
export function onUnauthorized(cb) {
  unauthorizedListeners.add(cb)
  return () => unauthorizedListeners.delete(cb)
}

/** 由 HTTP 层在收到 401 时调用，触发全局“需要令牌”引导。 */
export function notifyUnauthorized() {
  unauthorizedListeners.forEach((cb) => cb())
}