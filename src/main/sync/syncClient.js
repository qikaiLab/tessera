const REQUEST_TIMEOUT_MS = 15_000
const MAX_RESPONSE_BYTES = 16 * 1024 * 1024

export function normalizeServerUrl(raw) {
  const trimmed = String(raw ?? '').trim().replace(/\/+$/, '')
  if (!trimmed) throw new Error('请输入同步服务器地址')
  let parsed
  try {
    parsed = new URL(trimmed)
  } catch {
    throw new Error('服务器地址格式无效，请以 http:// 或 https:// 开头')
  }
  if (parsed.protocol !== 'http:' && parsed.protocol !== 'https:') {
    throw new Error('仅支持 http:// 或 https:// 协议的同步服务器')
  }
  if (!parsed.hostname) {
    throw new Error('服务器地址缺少主机名')
  }
  const pathname = parsed.pathname.replace(/\/+$/, '')
  return `${parsed.origin}${pathname}`
}

export class SyncHttpError extends Error {
  constructor(message, { status = 0, code = 'NETWORK_ERROR' } = {}) {
    super(message)
    this.status = status
    this.code = code
  }
}

async function readBoundedText(response, maxBytes) {
  const declared = Number.parseInt(response.headers?.get?.('content-length') || '', 10)
  if (Number.isFinite(declared) && declared > maxBytes) {
    throw new SyncHttpError('同步服务器响应体积超出限制', { status: response.status, code: 'RESPONSE_TOO_LARGE' })
  }
  if (!response.body || typeof response.body.getReader !== 'function') {
    const text = await response.text()
    if (Buffer.byteLength(text, 'utf8') > maxBytes) {
      throw new SyncHttpError('同步服务器响应体积超出限制', { status: response.status, code: 'RESPONSE_TOO_LARGE' })
    }
    return text
  }
  const reader = response.body.getReader()
  const chunks = []
  let total = 0
  try {
    while (true) {
      const { done, value } = await reader.read()
      if (done) break
      total += value.byteLength
      if (total > maxBytes) {
        await reader.cancel().catch(() => {})
        throw new SyncHttpError('同步服务器响应体积超出限制', { status: response.status, code: 'RESPONSE_TOO_LARGE' })
      }
      chunks.push(Buffer.from(value))
    }
  } finally {
    reader.releaseLock?.()
  }
  return Buffer.concat(chunks).toString('utf8')
}

export function createSyncClient({ fetchImpl = globalThis.fetch, timeoutMs = REQUEST_TIMEOUT_MS, maxResponseBytes = MAX_RESPONSE_BYTES } = {}) {
  async function request(serverUrl, endpoint, { method = 'GET', token, body, signal } = {}) {
    const base = normalizeServerUrl(serverUrl)
    const headers = { Accept: 'application/json' }
    if (token) headers.Authorization = `Bearer ${token}`
    if (body !== undefined) headers['Content-Type'] = 'application/json'

    const timeoutSignal = AbortSignal.timeout(timeoutMs)
    const combinedSignal = signal ? AbortSignal.any([signal, timeoutSignal]) : timeoutSignal

    let response
    try {
      response = await fetchImpl(`${base}${endpoint}`, {
        method,
        headers,
        body: body !== undefined ? JSON.stringify(body) : undefined,
        signal: combinedSignal
      })
    } catch (error) {
      if (signal?.aborted) {
        throw new SyncHttpError('同步已取消', { code: 'ABORTED' })
      }
      if (error?.name === 'TimeoutError' || error?.name === 'AbortError') {
        throw new SyncHttpError('连接同步服务器超时，请检查网络或服务器端口是否已放行', { code: 'TIMEOUT' })
      }
      throw new SyncHttpError(`无法连接到同步服务器：${error?.message || '网络异常'}`, { code: 'NETWORK_ERROR' })
    }

    let data = null
    try {
      const rawText = await readBoundedText(response, maxResponseBytes)
      data = JSON.parse(rawText)
    } catch (error) {
      if (error instanceof SyncHttpError) throw error
      throw new SyncHttpError(`服务器返回了无法识别的响应（HTTP ${response.status}）`, {
        status: response.status,
        code: 'INVALID_RESPONSE'
      })
    }

    if (!response.ok || !data?.ok) {
      const code = data?.error?.code || `HTTP_${response.status}`
      const message = data?.error?.message || `请求失败（HTTP ${response.status}）`
      throw new SyncHttpError(message, { status: response.status, code })
    }

    return data
  }

  return {
    health: (serverUrl, opts) => request(serverUrl, '/api/v1/health', opts),
    register: (serverUrl, payload, opts) => request(serverUrl, '/api/v1/auth/register', { method: 'POST', body: payload, ...opts }),
    login: (serverUrl, payload, opts) => request(serverUrl, '/api/v1/auth/login', { method: 'POST', body: payload, ...opts }),
    logout: (serverUrl, token, opts) => request(serverUrl, '/api/v1/auth/logout', { method: 'POST', token, ...opts }),
    me: (serverUrl, token, opts) => request(serverUrl, '/api/v1/auth/me', { token, ...opts }),
    pullChanges: (serverUrl, token, { since = 0, limit = 500, signal } = {}) =>
      request(serverUrl, `/api/v1/sync/changes?since=${encodeURIComponent(since)}&limit=${encodeURIComponent(limit)}`, { token, signal }),
    pushMutations: (serverUrl, token, { deviceId, mutations, signal }) =>
      request(serverUrl, '/api/v1/sync/push', { method: 'POST', token, body: { deviceId, mutations }, signal })
  }
}
