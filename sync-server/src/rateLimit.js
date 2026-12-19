const MAX_BUCKETS = 2000
const SWEEP_INTERVAL_MS = 30_000

export function createRateLimiter({ windowMs = 15 * 60 * 1000, maxAttempts = 30, now = Date.now } = {}) {
  const buckets = new Map()
  let lastSweep = 0

  function sweep(current, cutoff) {
    if (current - lastSweep < SWEEP_INTERVAL_MS && buckets.size < MAX_BUCKETS) return
    lastSweep = current
    for (const [key, list] of buckets.entries()) {
      const kept = list.filter(ts => ts > cutoff)
      if (kept.length === 0) buckets.delete(key)
      else buckets.set(key, kept)
    }
    // Bound total tracked keys under distributed/forged traffic.
    while (buckets.size >= MAX_BUCKETS) {
      const oldestKey = buckets.keys().next().value
      if (oldestKey === undefined) break
      buckets.delete(oldestKey)
    }
  }

  return {
    consume(key) {
      const current = now()
      const cutoff = current - windowMs
      sweep(current, cutoff)
      const list = (buckets.get(key) || []).filter(ts => ts > cutoff)
      // Refresh Map insertion order so active keys stay hot.
      buckets.delete(key)
      if (list.length >= maxAttempts) {
        buckets.set(key, list)
        const retryAfterSec = Math.max(1, Math.ceil((list[0] + windowMs - current) / 1000))
        return { allowed: false, retryAfterSec }
      }
      list.push(current)
      buckets.set(key, list)
      return { allowed: true, remaining: maxAttempts - list.length }
    },
    reset() {
      buckets.clear()
      lastSweep = 0
    }
  }
}
