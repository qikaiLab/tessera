import http from 'node:http'
import { URL } from 'node:url'
import { createRateLimiter } from './rateLimit.js'
import { createSyncService } from './syncService.js'
import { ApiError } from './validation.js'

const SECURITY_HEADERS = {
  'Content-Type': 'application/json; charset=utf-8',
  'Cache-Control': 'no-store',
  'X-Content-Type-Options': 'nosniff',
  'X-Frame-Options': 'DENY'
}

function sendJson(res, status, body, extraHeaders = {}) {
  if (res.writableEnded) return
  const payload = JSON.stringify(body)
  res.writeHead(status, {
    ...SECURITY_HEADERS,
    'Content-Length': Buffer.byteLength(payload),
    ...extraHeaders
  })
  res.end(payload)
}

async function readJsonBody(req, maxBytes) {
  const contentLengthHeader = req.headers['content-length']
  if (contentLengthHeader !== undefined) {
    const declared = Number.parseInt(String(contentLengthHeader), 10)
    if (Number.isFinite(declared) && declared > maxBytes) {
      throw new ApiError(413, 'PAYLOAD_TOO_LARGE', '请求体过大', { Connection: 'close' })
    }
  }

  return new Promise((resolve, reject) => {
    const chunks = []
    let total = 0
    let done = false

    const fail = (err) => {
      if (done) return
      done = true
      reject(err)
    }

    req.on('data', (chunk) => {
      if (done) return
      total += chunk.length
      if (total > maxBytes) {
        req.pause()
        fail(new ApiError(413, 'PAYLOAD_TOO_LARGE', '请求体过大', { Connection: 'close' }))
        return
      }
      chunks.push(chunk)
    })
    req.on('error', (err) => fail(err))
    req.on('close', () => {
      if (!done && !req.complete) {
        fail(new ApiError(400, 'CLIENT_ABORTED', '客户端中断了请求'))
      }
    })
    req.on('end', () => {
      if (done) return
      done = true
      const raw = Buffer.concat(chunks).toString('utf8').trim()
      if (!raw) {
        resolve({})
        return
      }
      try {
        const parsed = JSON.parse(raw)
        if (!parsed || typeof parsed !== 'object' || Array.isArray(parsed)) {
          reject(new ApiError(400, 'INVALID_JSON', '请求体必须是 JSON 对象'))
          return
        }
        resolve(parsed)
      } catch {
        reject(new ApiError(400, 'INVALID_JSON', 'JSON 格式无效'))
      }
    })
  })
}

function getClientIp(req, trustProxy) {
  if (trustProxy) {
    const forwarded = req.headers['x-forwarded-for']
    if (typeof forwarded === 'string' && forwarded.trim()) {
      // Take the rightmost entry appended by our trusted reverse proxy (Caddy/Nginx).
      const parts = forwarded.split(',').map(part => part.trim()).filter(Boolean)
      if (parts.length > 0) return parts[parts.length - 1]
    }
    const realIp = req.headers['x-real-ip']
    if (typeof realIp === 'string' && realIp.trim()) return realIp.trim()
  }
  return req.socket?.remoteAddress || 'unknown'
}

function extractBearerToken(req) {
  const header = req.headers.authorization || ''
  if (!header.startsWith('Bearer ')) return ''
  return header.slice('Bearer '.length).trim()
}

export function createSyncHttpServer({ db, config, service: providedService, now = () => new Date() }) {
  const service = providedService || createSyncService(db, {
    sessionTtlDays: config.sessionTtlDays,
    now
  })
  const authLimiter = createRateLimiter({
    windowMs: config.authRateLimitWindowMs,
    maxAttempts: config.authRateLimitMax,
    now: () => now().getTime()
  })

  function enforceAuthRateLimit(req, keySuffix) {
    const ip = getClientIp(req, config.trustProxy)
    const result = authLimiter.consume(`${ip}:${keySuffix}`)
    if (!result.allowed) {
      throw new ApiError(
        429,
        'RATE_LIMITED',
        `尝试次数过多，请 ${result.retryAfterSec} 秒后再试`,
        { 'Retry-After': String(result.retryAfterSec) }
      )
    }
  }

  const server = http.createServer(async (req, res) => {
    try {
      let url
      try {
        url = new URL(req.url || '/', 'http://localhost')
      } catch {
        throw new ApiError(400, 'INVALID_URL', '请求地址格式无效')
      }
      const pathname = url.pathname.replace(/\/+$/, '') || '/'
      const method = (req.method || 'GET').toUpperCase()

      if (method === 'GET' && pathname === '/api/v1/health') {
        sendJson(res, 200, {
          ok: true,
          service: 'tessera-sync',
          protocolVersion: 1,
          serverTime: now().toISOString()
        })
        return
      }

      if (method === 'POST' && pathname === '/api/v1/auth/register') {
        enforceAuthRateLimit(req, 'register')
        const body = await readJsonBody(req, 32 * 1024)
        const data = service.register(body)
        sendJson(res, 201, { ok: true, ...data })
        return
      }

      if (method === 'POST' && pathname === '/api/v1/auth/login') {
        enforceAuthRateLimit(req, 'login')
        const body = await readJsonBody(req, 32 * 1024)
        const data = service.login(body)
        sendJson(res, 200, { ok: true, ...data })
        return
      }

      if (method === 'POST' && pathname === '/api/v1/auth/logout') {
        const auth = service.authenticate(extractBearerToken(req))
        service.logout(auth.sessionId)
        sendJson(res, 200, { ok: true })
        return
      }

      if (method === 'GET' && pathname === '/api/v1/auth/me') {
        const auth = service.authenticate(extractBearerToken(req))
        sendJson(res, 200, {
          ok: true,
          user: { id: auth.userId, username: auth.username },
          deviceId: auth.deviceId,
          latestRev: auth.latestRev
        })
        return
      }

      if (method === 'GET' && pathname === '/api/v1/sync/changes') {
        const auth = service.authenticate(extractBearerToken(req))
        const since = url.searchParams.has('since') ? url.searchParams.get('since') : 0
        const limit = url.searchParams.has('limit') ? url.searchParams.get('limit') : undefined
        const data = service.pullChanges(auth.userId, { since, limit })
        sendJson(res, 200, { ok: true, ...data })
        return
      }

      if (method === 'POST' && pathname === '/api/v1/sync/push') {
        const auth = service.authenticate(extractBearerToken(req))
        const body = await readJsonBody(req, config.maxBodyBytes)
        // Always bind updated_by_device to the authenticated session's deviceId.
        const data = service.pushMutations(auth.userId, auth.deviceId, body.mutations)
        sendJson(res, 200, { ok: true, ...data })
        return
      }

      sendJson(res, 404, { ok: false, error: { code: 'NOT_FOUND', message: '接口不存在' } })
    } catch (error) {
      if (error instanceof ApiError) {
        sendJson(res, error.status, {
          ok: false,
          error: { code: error.code, message: error.message }
        }, error.extraHeaders)
        if (error.status === 413) {
          res.once('finish', () => req.destroy())
        }
        return
      }
      console.error('[tessera-sync] unhandled error:', error)
      sendJson(res, 500, {
        ok: false,
        error: { code: 'INTERNAL_ERROR', message: '服务器内部错误' }
      })
    }
  })

  return { server, service, authLimiter }
}
