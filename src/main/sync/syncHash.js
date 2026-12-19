import { createHash } from 'node:crypto'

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
