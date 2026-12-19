import path from 'node:path'

function parsePositiveInt(raw, fallback) {
  const parsed = Number.parseInt(String(raw ?? ''), 10)
  return Number.isFinite(parsed) && parsed > 0 ? parsed : fallback
}

export function loadServerConfig(env = process.env, cwd = process.cwd()) {
  const dataDir = path.resolve(cwd, env.DATA_DIR || './data')
  const dbPath = env.DB_PATH ? path.resolve(cwd, env.DB_PATH) : path.join(dataDir, 'tessera-sync.sqlite')
  return {
    host: env.HOST || '0.0.0.0',
    port: parsePositiveInt(env.PORT, 8787),
    dataDir,
    dbPath,
    maxBodyBytes: parsePositiveInt(env.MAX_BODY_BYTES, 8 * 1024 * 1024),
    sessionTtlDays: parsePositiveInt(env.SESSION_TTL_DAYS, 90),
    authRateLimitWindowMs: parsePositiveInt(env.AUTH_RATE_LIMIT_WINDOW_MS, 15 * 60 * 1000),
    authRateLimitMax: parsePositiveInt(env.AUTH_RATE_LIMIT_MAX, 30),
    trustProxy: env.TRUST_PROXY === '1' || env.TRUST_PROXY === 'true'
  }
}
