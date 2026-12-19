import { createHash, randomBytes, scryptSync, timingSafeEqual } from 'node:crypto'

const SCRYPT_KEYLEN = 64
const SCRYPT_OPTIONS = { N: 16384, r: 8, p: 1 }

// Precomputed dummy hash used when a username does not exist during login so verification time
// stays comparable to a real scrypt check.
const DUMMY_PASSWORD_HASH = hashPassword('tessera-dummy-timing-guard-password')

export function hashPassword(password) {
  const salt = randomBytes(16).toString('hex')
  const derived = scryptSync(password, salt, SCRYPT_KEYLEN, SCRYPT_OPTIONS).toString('hex')
  return `scrypt$${SCRYPT_OPTIONS.N}$${SCRYPT_OPTIONS.r}$${SCRYPT_OPTIONS.p}$${salt}$${derived}`
}

export function verifyPassword(password, storedHash) {
  if (typeof storedHash !== 'string' || typeof password !== 'string') return false
  const parts = storedHash.split('$')
  if (parts.length !== 6 || parts[0] !== 'scrypt') return false
  const [, nStr, rStr, pStr, salt, expectedHex] = parts
  const N = Number.parseInt(nStr, 10)
  const r = Number.parseInt(rStr, 10)
  const p = Number.parseInt(pStr, 10)
  if (!Number.isFinite(N) || !Number.isFinite(r) || !Number.isFinite(p)) return false
  if (!expectedHex || expectedHex.length % 2 !== 0) return false
  try {
    const expected = Buffer.from(expectedHex, 'hex')
    if (expected.length === 0) return false
    const actual = scryptSync(password, salt, expected.length, { N, r, p })
    return actual.length === expected.length && timingSafeEqual(actual, expected)
  } catch {
    return false
  }
}

export function verifyDummyPassword(password) {
  verifyPassword(typeof password === 'string' ? password : '', DUMMY_PASSWORD_HASH)
}

export function generateSessionToken() {
  return `ts_${randomBytes(32).toString('base64url')}`
}

// Human-friendly single-use whitelist invite code (e.g. TSR-8K4M-9P2X-Q7NB).
const INVITE_ALPHABET = '23456789ABCDEFGHJKLMNPQRSTUVWXYZ'

export function generateInviteCode() {
  const bytes = randomBytes(12)
  let raw = ''
  for (let i = 0; i < bytes.length; i += 1) {
    raw += INVITE_ALPHABET[bytes[i] % INVITE_ALPHABET.length]
  }
  return `TSR-${raw.slice(0, 4)}-${raw.slice(4, 8)}-${raw.slice(8, 12)}`
}

export function normalizeInviteCode(code) {
  return String(code ?? '').trim().toUpperCase()
}

export function sha256Hex(value) {
  return createHash('sha256').update(String(value)).digest('hex')
}

export function canonicalJson(value, depth = 0) {
  if (depth > 128) throw new Error('JSON nesting too deep')
  if (Array.isArray(value)) return value.map(item => canonicalJson(item, depth + 1))
  if (!value || typeof value !== 'object') return value
  const sorted = Object.create(null)
  for (const key of Object.keys(value).sort()) {
    const child = value[key]
    if (child !== undefined) sorted[key] = canonicalJson(child, depth + 1)
  }
  return sorted
}

export function computeEntityContentHash(payload, deleted) {
  if (deleted) return 'DELETED'
  return sha256Hex(JSON.stringify(canonicalJson(payload)))
}
