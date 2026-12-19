import {
  computeEntityContentHash,
  generateInviteCode,
  generateSessionToken,
  hashPassword,
  normalizeInviteCode,
  sha256Hex,
  verifyDummyPassword,
  verifyPassword
} from './crypto.js'
import { runInTransaction } from './db.js'
import {
  ApiError,
  parseNonNegativeSafeInt,
  validateDeviceInfo,
  validateMutation,
  validatePassword,
  validateUsername
} from './validation.js'

const MAX_PULL_LIMIT = 1000
const DEFAULT_PULL_LIMIT = 500
const MAX_PUSH_MUTATIONS = 200
const SESSION_TOUCH_INTERVAL_MS = 5 * 60 * 1000

function formatEntityRow(row) {
  return {
    entityId: row.entity_id,
    entityType: row.entity_type,
    payload: row.deleted ? null : JSON.parse(row.payload_json),
    deleted: Boolean(row.deleted),
    contentHash: row.content_hash,
    clientUpdatedAt: row.client_updated_at,
    rev: row.rev,
    updatedByDevice: row.updated_by_device,
    serverUpdatedAt: row.server_updated_at
  }
}

export function createSyncService(db, { sessionTtlDays = 90, now = () => new Date() } = {}) {
  const isoNow = () => now().toISOString()
  const sessionExpiry = () => new Date(now().getTime() + sessionTtlDays * 24 * 60 * 60 * 1000).toISOString()

  function createSessionForUser(userId, device) {
    const token = generateSessionToken()
    const tokenHash = sha256Hex(token)
    const createdAt = isoNow()
    const expiresAt = sessionExpiry()
    db.prepare(`
      INSERT INTO sessions (token_hash, user_id, device_id, device_name, platform, created_at, last_used_at, expires_at)
      VALUES (?, ?, ?, ?, ?, ?, ?, ?)
    `).run(tokenHash, userId, device.deviceId, device.deviceName, device.platform, createdAt, createdAt, expiresAt)
    return { token, expiresAt }
  }

  return {
    // ─── Whitelist & Admin operations ───────────────────────────────────────

    createInvite({ label = '', expiresInDays = null } = {}) {
      const code = generateInviteCode()
      const codeHash = sha256Hex(code)
      const codeHint = `${code.slice(0, 8)}...${code.slice(-4)}`
      const createdAt = isoNow()
      let expiresAt = null
      if (expiresInDays !== null && expiresInDays !== undefined) {
        const days = Number(expiresInDays)
        if (!Number.isFinite(days) || days <= 0) throw new ApiError(400, 'INVALID_EXPIRY', '过期天数必须大于 0')
        expiresAt = new Date(now().getTime() + days * 24 * 60 * 60 * 1000).toISOString()
      }
      const cleanLabel = String(label ?? '').trim().slice(0, 80)
      const info = db.prepare(`
        INSERT INTO invites (code_hash, code_hint, label, created_at, expires_at)
        VALUES (?, ?, ?, ?, ?)
      `).run(codeHash, codeHint, cleanLabel, createdAt, expiresAt)
      return {
        id: Number(info.lastInsertRowid),
        code,
        codeHint,
        label: cleanLabel,
        createdAt,
        expiresAt
      }
    },

    listInvites() {
      return db.prepare(`
        SELECT i.id, i.code_hint, i.label, i.created_at, i.expires_at, i.revoked, i.used_at, u.username AS used_by
        FROM invites i
        LEFT JOIN users u ON u.id = i.used_by_user_id
        ORDER BY i.id DESC
      `).all().map(row => ({
        id: row.id,
        codeHint: row.code_hint,
        label: row.label,
        createdAt: row.created_at,
        expiresAt: row.expires_at,
        revoked: Boolean(row.revoked),
        usedAt: row.used_at,
        usedBy: row.used_by || null
      }))
    },

    revokeInvite(idOrCode) {
      const numericId = Number(idOrCode)
      let result
      if (Number.isInteger(numericId) && String(numericId) === String(idOrCode).trim()) {
        result = db.prepare('UPDATE invites SET revoked = 1 WHERE id = ? AND used_by_user_id IS NULL').run(numericId)
      } else {
        const hash = sha256Hex(normalizeInviteCode(idOrCode))
        result = db.prepare('UPDATE invites SET revoked = 1 WHERE code_hash = ? AND used_by_user_id IS NULL').run(hash)
      }
      return result.changes > 0
    },

    listUsers() {
      const ts = isoNow()
      return db.prepare(`
        SELECT
          u.id, u.username, u.disabled, u.latest_rev, u.created_at, u.updated_at,
          (SELECT COUNT(*) FROM entities e WHERE e.user_id = u.id AND e.deleted = 0) AS entity_count,
          (SELECT COUNT(*) FROM sessions s WHERE s.user_id = u.id AND s.revoked = 0 AND s.expires_at >= ?) AS active_sessions
        FROM users u
        ORDER BY u.id ASC
      `).all(ts).map(row => ({
        id: row.id,
        username: row.username,
        disabled: Boolean(row.disabled),
        latestRev: row.latest_rev,
        entityCount: row.entity_count,
        activeSessions: row.active_sessions,
        createdAt: row.created_at,
        updatedAt: row.updated_at
      }))
    },

    setUserDisabled(username, disabled) {
      const ts = isoNow()
      return runInTransaction(db, () => {
        const user = db.prepare('SELECT id FROM users WHERE username = ?').get(username)
        if (!user) return false
        db.prepare('UPDATE users SET disabled = ?, updated_at = ? WHERE id = ?').run(disabled ? 1 : 0, ts, user.id)
        if (disabled) {
          db.prepare('UPDATE sessions SET revoked = 1 WHERE user_id = ?').run(user.id)
        }
        return true
      })
    },

    resetUserPassword(username, newPassword) {
      validatePassword(newPassword)
      const ts = isoNow()
      const passwordHash = hashPassword(newPassword)
      return runInTransaction(db, () => {
        const user = db.prepare('SELECT id FROM users WHERE username = ?').get(username)
        if (!user) return false
        db.prepare('UPDATE users SET password_hash = ?, updated_at = ? WHERE id = ?').run(passwordHash, ts, user.id)
        db.prepare('UPDATE sessions SET revoked = 1 WHERE user_id = ?').run(user.id)
        return true
      })
    },

    // ─── Auth API ───────────────────────────────────────────────────────────

    register(body = {}) {
      const inviteCode = normalizeInviteCode(body.inviteCode)
      if (!inviteCode) throw new ApiError(400, 'INVALID_INVITE', '请输入白名单邀请码')
      const username = validateUsername(body.username)
      const password = validatePassword(body.password)
      const device = validateDeviceInfo(body)
      const codeHash = sha256Hex(inviteCode)
      // Hash password outside the SQLite write lock.
      const passwordHash = hashPassword(password)
      const ts = isoNow()

      return runInTransaction(db, () => {
        const invite = db.prepare('SELECT * FROM invites WHERE code_hash = ?').get(codeHash)
        if (!invite || invite.revoked || invite.used_by_user_id !== null) {
          throw new ApiError(403, 'INVALID_INVITE', '邀请码无效、已被使用或已失效')
        }
        if (invite.expires_at && invite.expires_at < ts) {
          throw new ApiError(403, 'INVITE_EXPIRED', '邀请码已过期')
        }

        const existing = db.prepare('SELECT id FROM users WHERE username = ?').get(username)
        if (existing) {
          throw new ApiError(409, 'USERNAME_TAKEN', '该用户名已被占用')
        }

        const userInfo = db.prepare(`
          INSERT INTO users (username, password_hash, created_at, updated_at)
          VALUES (?, ?, ?, ?)
        `).run(username, passwordHash, ts, ts)
        const userId = Number(userInfo.lastInsertRowid)

        db.prepare('UPDATE invites SET used_by_user_id = ?, used_at = ? WHERE id = ?').run(userId, ts, invite.id)
        const session = createSessionForUser(userId, device)

        return {
          token: session.token,
          expiresAt: session.expiresAt,
          user: { id: userId, username },
          deviceId: device.deviceId
        }
      })
    },

    login(body = {}) {
      const username = typeof body.username === 'string' ? body.username.trim() : ''
      const password = typeof body.password === 'string' ? body.password : ''
      if (!username || !password || password.length > 128) {
        throw new ApiError(400, 'MISSING_CREDENTIALS', '请输入有效的用户名和密码')
      }
      const device = validateDeviceInfo(body)

      const user = db.prepare('SELECT id, username, password_hash, disabled FROM users WHERE username = ?').get(username)
      if (!user) {
        verifyDummyPassword(password)
        throw new ApiError(401, 'INVALID_CREDENTIALS', '用户名或密码错误')
      }
      if (!verifyPassword(password, user.password_hash)) {
        throw new ApiError(401, 'INVALID_CREDENTIALS', '用户名或密码错误')
      }
      if (user.disabled) {
        throw new ApiError(403, 'ACCOUNT_DISABLED', '该账号已被停用，请联系管理员')
      }

      const session = createSessionForUser(user.id, device)
      return {
        token: session.token,
        expiresAt: session.expiresAt,
        user: { id: user.id, username: user.username },
        deviceId: device.deviceId
      }
    },

    authenticate(token) {
      if (typeof token !== 'string' || !token.startsWith('ts_')) {
        throw new ApiError(401, 'UNAUTHORIZED', '未登录或登录已失效')
      }
      const tokenHash = sha256Hex(token)
      const current = now()
      const ts = current.toISOString()
      const row = db.prepare(`
        SELECT s.id AS session_id, s.device_id, s.expires_at, s.revoked, s.last_used_at,
               u.id AS user_id, u.username, u.disabled, u.latest_rev
        FROM sessions s
        JOIN users u ON u.id = s.user_id
        WHERE s.token_hash = ?
      `).get(tokenHash)

      if (!row || row.revoked || row.expires_at < ts) {
        throw new ApiError(401, 'UNAUTHORIZED', '登录状态已过期，请重新登录')
      }
      if (row.disabled) {
        throw new ApiError(403, 'ACCOUNT_DISABLED', '该账号已被停用')
      }

      const lastUsedMs = Date.parse(row.last_used_at || '')
      if (!Number.isFinite(lastUsedMs) || current.getTime() - lastUsedMs >= SESSION_TOUCH_INTERVAL_MS) {
        db.prepare('UPDATE sessions SET last_used_at = ? WHERE id = ?').run(ts, row.session_id)
      }

      return {
        sessionId: row.session_id,
        userId: row.user_id,
        username: row.username,
        deviceId: row.device_id,
        latestRev: row.latest_rev
      }
    },

    logout(sessionId) {
      db.prepare('UPDATE sessions SET revoked = 1 WHERE id = ?').run(sessionId)
      return { revoked: true }
    },

    // ─── Sync API ───────────────────────────────────────────────────────────

    pullChanges(userId, { since = 0, limit = DEFAULT_PULL_LIMIT } = {}) {
      const parsedSince = parseNonNegativeSafeInt(since, 0, 'INVALID_SINCE', 'since 参数必须是非负整数')
      const parsedLimit = Math.min(
        MAX_PULL_LIMIT,
        Math.max(1, parseNonNegativeSafeInt(limit, DEFAULT_PULL_LIMIT, 'INVALID_LIMIT', 'limit 参数无效'))
      )

      const user = db.prepare('SELECT latest_rev, disabled FROM users WHERE id = ?').get(userId)
      if (!user) throw new ApiError(401, 'UNAUTHORIZED', '账号不存在')
      if (user.disabled) throw new ApiError(403, 'ACCOUNT_DISABLED', '该账号已被停用')

      const resetRequired = parsedSince > user.latest_rev
      const effectiveSince = resetRequired ? 0 : parsedSince

      const rows = db.prepare(`
        SELECT entity_id, entity_type, payload_json, deleted, content_hash, client_updated_at, rev, updated_by_device, server_updated_at
        FROM entities
        WHERE user_id = ? AND rev > ?
        ORDER BY rev ASC
        LIMIT ?
      `).all(userId, effectiveSince, parsedLimit + 1)

      const hasMore = rows.length > parsedLimit
      const page = hasMore ? rows.slice(0, parsedLimit) : rows
      const items = page.map(formatEntityRow)
      const cursorRev = items.length > 0 ? items[items.length - 1].rev : user.latest_rev

      return {
        items,
        hasMore,
        cursorRev,
        latestRev: user.latest_rev,
        resetRequired,
        serverTime: isoNow()
      }
    },

    pushMutations(userId, deviceId, rawMutations) {
      if (!Array.isArray(rawMutations)) {
        throw new ApiError(400, 'INVALID_MUTATIONS', 'mutations 必须是数组')
      }
      if (rawMutations.length > MAX_PUSH_MUTATIONS) {
        throw new ApiError(400, 'TOO_MANY_MUTATIONS', `单次最多提交 ${MAX_PUSH_MUTATIONS} 条变更`)
      }

      const mutations = rawMutations.map(validateMutation)
      const seenIds = new Set()
      for (const mutation of mutations) {
        if (seenIds.has(mutation.entityId)) {
          throw new ApiError(400, 'DUPLICATE_ENTITY_ID', `单次请求中存在重复的实体标识：${mutation.entityId}`)
        }
        seenIds.add(mutation.entityId)
      }

      const ts = isoNow()

      return runInTransaction(db, () => {
        const userRow = db.prepare('SELECT latest_rev, disabled FROM users WHERE id = ?').get(userId)
        if (!userRow) throw new ApiError(401, 'UNAUTHORIZED', '账号不存在')
        if (userRow.disabled) throw new ApiError(403, 'ACCOUNT_DISABLED', '该账号已被停用')
        let latestRev = userRow.latest_rev

        const selectEntity = db.prepare(`
          SELECT entity_id, entity_type, payload_json, deleted, content_hash, client_updated_at, rev, updated_by_device, server_updated_at
          FROM entities
          WHERE user_id = ? AND entity_id = ?
        `)
        const upsertEntity = db.prepare(`
          INSERT INTO entities (
            user_id, entity_id, entity_type, payload_json, deleted, content_hash,
            client_updated_at, rev, updated_by_device, server_updated_at
          ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
          ON CONFLICT(user_id, entity_id) DO UPDATE SET
            entity_type = excluded.entity_type,
            payload_json = excluded.payload_json,
            deleted = excluded.deleted,
            content_hash = excluded.content_hash,
            client_updated_at = excluded.client_updated_at,
            rev = excluded.rev,
            updated_by_device = excluded.updated_by_device,
            server_updated_at = excluded.server_updated_at
        `)

        const results = []
        for (const mutation of mutations) {
          let contentHash
          try {
            contentHash = computeEntityContentHash(mutation.payload, mutation.deleted)
          } catch {
            throw new ApiError(400, 'INVALID_PAYLOAD', `实体 ${mutation.entityId} 数据层级过深或无效`)
          }

          if (mutation.baseRev > latestRev) {
            throw new ApiError(409, 'STALE_CURSOR', '同步游标领先于服务端版本，请先重新拉取')
          }

          const existing = selectEntity.get(userId, mutation.entityId)

          if (existing) {
            const sameContent = Boolean(existing.deleted) === mutation.deleted && existing.content_hash === contentHash
            if (sameContent) {
              results.push({
                entityId: mutation.entityId,
                status: 'applied',
                rev: existing.rev,
                contentHash: existing.content_hash,
                idempotent: true
              })
              continue
            }
            if (existing.rev > mutation.baseRev) {
              results.push({
                entityId: mutation.entityId,
                status: 'conflict',
                serverItem: formatEntityRow(existing)
              })
              continue
            }
          }

          latestRev += 1
          const payloadJson = mutation.deleted ? null : JSON.stringify(mutation.payload)
          upsertEntity.run(
            userId,
            mutation.entityId,
            mutation.entityType,
            payloadJson,
            mutation.deleted ? 1 : 0,
            contentHash,
            mutation.clientUpdatedAt,
            latestRev,
            deviceId,
            ts
          )
          results.push({
            entityId: mutation.entityId,
            status: 'applied',
            rev: latestRev,
            contentHash
          })
        }

        if (latestRev !== userRow.latest_rev) {
          db.prepare('UPDATE users SET latest_rev = ?, updated_at = ? WHERE id = ?').run(latestRev, ts, userId)
        }

        return {
          results,
          latestRev,
          serverTime: ts
        }
      })
    }
  }
}
