import assert from 'node:assert/strict'
import { describe, it, afterEach } from 'node:test'
import { openSyncDatabase } from '../src/db.js'
import { createSyncHttpServer } from '../src/server.js'

const activeServers = []

async function startTestServer(overrides = {}) {
  const db = openSyncDatabase(':memory:')
  const config = {
    sessionTtlDays: 90,
    maxBodyBytes: 2 * 1024 * 1024,
    authRateLimitWindowMs: 60_000,
    authRateLimitMax: 20,
    trustProxy: false,
    ...overrides
  }
  const { server, service, authLimiter } = createSyncHttpServer({ db, config })
  await new Promise((resolve) => server.listen(0, '127.0.0.1', resolve))
  const { port } = server.address()
  const baseUrl = `http://127.0.0.1:${port}`
  activeServers.push({ server, db })
  return { baseUrl, server, service, db, authLimiter }
}

async function api(baseUrl, path, { method = 'GET', token, body } = {}) {
  const headers = {}
  if (token) headers.Authorization = `Bearer ${token}`
  if (body !== undefined) headers['Content-Type'] = 'application/json'
  const res = await fetch(`${baseUrl}${path}`, {
    method,
    headers,
    body: body !== undefined ? JSON.stringify(body) : undefined
  })
  const json = await res.json()
  return { status: res.status, json }
}

afterEach(async () => {
  while (activeServers.length > 0) {
    const { server, db } = activeServers.pop()
    await new Promise((resolve) => server.close(resolve))
    db.close()
  }
})

describe('tessera sync-server', () => {
  it('exposes health check without auth', async () => {
    const { baseUrl } = await startTestServer()
    const { status, json } = await api(baseUrl, '/api/v1/health')
    assert.equal(status, 200)
    assert.equal(json.ok, true)
    assert.equal(json.service, 'tessera-sync')
    assert.equal(json.protocolVersion, 1)
  })

  it('enforces single-use whitelist invite registration, login, logout, disable, and password reset', async () => {
    const { baseUrl, service } = await startTestServer()

    // Registration without valid invite is rejected.
    const bad = await api(baseUrl, '/api/v1/auth/register', {
      method: 'POST',
      body: { inviteCode: 'TSR-FAKE-CODE-1234', username: 'alice', password: 'password123', deviceId: 'win-001', platform: 'windows' }
    })
    assert.equal(bad.status, 403)
    assert.equal(bad.json.error.code, 'INVALID_INVITE')

    // Create invite and register alice.
    const invite = service.createInvite({ label: 'Alice' })
    const reg = await api(baseUrl, '/api/v1/auth/register', {
      method: 'POST',
      body: { inviteCode: invite.code.toLowerCase(), username: 'alice', password: 'password123', deviceId: 'win-001', deviceName: 'Windows PC', platform: 'windows' }
    })
    assert.equal(reg.status, 201)
    assert.equal(reg.json.ok, true)
    assert.ok(reg.json.token.startsWith('ts_'))
    assert.equal(reg.json.user.username, 'alice')

    // Reusing the same invite code fails.
    const reuse = await api(baseUrl, '/api/v1/auth/register', {
      method: 'POST',
      body: { inviteCode: invite.code, username: 'bob', password: 'password123', deviceId: 'and-001', platform: 'android' }
    })
    assert.equal(reuse.status, 403)

    // Login from a second device (Android).
    const login = await api(baseUrl, '/api/v1/auth/login', {
      method: 'POST',
      body: { username: 'alice', password: 'password123', deviceId: 'and-001', deviceName: 'Pixel', platform: 'android' }
    })
    assert.equal(login.status, 200)
    const androidToken = login.json.token

    // Auth me works.
    const me = await api(baseUrl, '/api/v1/auth/me', { token: androidToken })
    assert.equal(me.status, 200)
    assert.equal(me.json.user.username, 'alice')

    // Logout revokes only that session.
    const logout = await api(baseUrl, '/api/v1/auth/logout', { method: 'POST', token: androidToken })
    assert.equal(logout.status, 200)
    const afterLogout = await api(baseUrl, '/api/v1/auth/me', { token: androidToken })
    assert.equal(afterLogout.status, 401)
    const winStillValid = await api(baseUrl, '/api/v1/auth/me', { token: reg.json.token })
    assert.equal(winStillValid.status, 200)

    // Disabling user immediately revokes all sessions and blocks login.
    assert.equal(service.setUserDisabled('alice', true), true)
    const disabledMe = await api(baseUrl, '/api/v1/auth/me', { token: reg.json.token })
    assert.equal(disabledMe.status, 401)
    const disabledLogin = await api(baseUrl, '/api/v1/auth/login', {
      method: 'POST',
      body: { username: 'alice', password: 'password123', deviceId: 'win-001', platform: 'windows' }
    })
    assert.equal(disabledLogin.status, 403)

    // Re-enable and reset password.
    assert.equal(service.setUserDisabled('alice', false), true)
    assert.equal(service.resetUserPassword('alice', 'newSecret999'), true)
    const oldPw = await api(baseUrl, '/api/v1/auth/login', {
      method: 'POST',
      body: { username: 'alice', password: 'password123', deviceId: 'win-001', platform: 'windows' }
    })
    assert.equal(oldPw.status, 401)
    const newPw = await api(baseUrl, '/api/v1/auth/login', {
      method: 'POST',
      body: { username: 'alice', password: 'newSecret999', deviceId: 'win-001', platform: 'windows' }
    })
    assert.equal(newPw.status, 200)
  })

  it('supports incremental pull pagination, optimistic-locking conflicts, idempotent push, and strict user isolation', async () => {
    const { baseUrl, service } = await startTestServer()

    const invA = service.createInvite({ label: 'A' })
    const invB = service.createInvite({ label: 'B' })
    const regA = await api(baseUrl, '/api/v1/auth/register', {
      method: 'POST',
      body: { inviteCode: invA.code, username: 'userA', password: 'password123', deviceId: 'win-A', platform: 'windows' }
    })
    const regB = await api(baseUrl, '/api/v1/auth/register', {
      method: 'POST',
      body: { inviteCode: invB.code, username: 'userB', password: 'password123', deviceId: 'win-B', platform: 'windows' }
    })
    const tokenA = regA.json.token
    const tokenB = regB.json.token

    // Push sections + two day entries + one note from Windows.
    const push1 = await api(baseUrl, '/api/v1/sync/push', {
      method: 'POST',
      token: tokenA,
      body: {
        deviceId: 'win-A',
        mutations: [
          {
            entityId: 'sections',
            entityType: 'sections',
            baseRev: 0,
            deleted: false,
            payload: [{ id: 'diary', name: '日记', type: 'text', resident: true, order: 0 }],
            clientUpdatedAt: '2026-12-19T10:00:00.000Z'
          },
          {
            entityId: 'day:2026-12-19:diary',
            entityType: 'day_entry',
            baseRev: 0,
            deleted: false,
            payload: { value: '{"type":"doc","content":[{"type":"paragraph","content":[{"type":"text","text":"Hello"}]}]}', updatedAt: '2026-12-19T10:00:00.000Z' },
            clientUpdatedAt: '2026-12-19T10:00:00.000Z'
          },
          {
            entityId: 'note:note-1',
            entityType: 'note',
            baseRev: 0,
            deleted: false,
            payload: { id: 'note-1', title: '备忘', content: { type: 'doc', content: [] }, createdAt: '2026-12-19T10:00:00.000Z', updatedAt: '2026-12-19T10:00:00.000Z', pinned: false, archived: false, fontSize: 14, dateLink: null },
            clientUpdatedAt: '2026-12-19T10:00:00.000Z'
          }
        ]
      }
    })
    assert.equal(push1.status, 200)
    assert.equal(push1.json.latestRev, 3)
    assert.deepEqual(push1.json.results.map(r => r.status), ['applied', 'applied', 'applied'])

    // User B sees NOTHING from User A.
    const pullB = await api(baseUrl, '/api/v1/sync/changes?since=0', { token: tokenB })
    assert.equal(pullB.status, 200)
    assert.equal(pullB.json.items.length, 0)
    assert.equal(pullB.json.latestRev, 0)

    // User A pulls with pagination (limit=2).
    const page1 = await api(baseUrl, '/api/v1/sync/changes?since=0&limit=2', { token: tokenA })
    assert.equal(page1.json.items.length, 2)
    assert.equal(page1.json.hasMore, true)
    assert.equal(page1.json.cursorRev, 2)

    const page2 = await api(baseUrl, `/api/v1/sync/changes?since=${page1.json.cursorRev}&limit=2`, { token: tokenA })
    assert.equal(page2.json.items.length, 1)
    assert.equal(page2.json.hasMore, false)
    assert.equal(page2.json.latestRev, 3)

    // Idempotent retry of same content with stale baseRev=0 succeeds without bumping rev.
    const idem = await api(baseUrl, '/api/v1/sync/push', {
      method: 'POST',
      token: tokenA,
      body: {
        deviceId: 'and-A',
        mutations: [
          {
            entityId: 'day:2026-12-19:diary',
            entityType: 'day_entry',
            baseRev: 0,
            deleted: false,
            payload: { value: '{"type":"doc","content":[{"type":"paragraph","content":[{"type":"text","text":"Hello"}]}]}', updatedAt: '2026-12-19T10:00:00.000Z' },
            clientUpdatedAt: '2026-12-19T10:00:00.000Z'
          }
        ]
      }
    })
    assert.equal(idem.status, 200)
    assert.equal(idem.json.results[0].status, 'applied')
    assert.equal(idem.json.results[0].rev, 2)
    assert.equal(idem.json.latestRev, 3)

    // Conflicting edit with stale baseRev=1 is rejected cleanly with serverItem.
    const conflict = await api(baseUrl, '/api/v1/sync/push', {
      method: 'POST',
      token: tokenA,
      body: {
        deviceId: 'and-A',
        mutations: [
          {
            entityId: 'day:2026-12-19:diary',
            entityType: 'day_entry',
            baseRev: 1,
            deleted: false,
            payload: { value: '{"type":"doc","content":[{"type":"paragraph","content":[{"type":"text","text":"Different"}]}]}', updatedAt: '2026-12-19T10:05:00.000Z' },
            clientUpdatedAt: '2026-12-19T10:05:00.000Z'
          }
        ]
      }
    })
    assert.equal(conflict.status, 200)
    assert.equal(conflict.json.results[0].status, 'conflict')
    assert.equal(conflict.json.results[0].serverItem.rev, 2)
    assert.equal(conflict.json.latestRev, 3)
  })

  it('rejects path traversal entity IDs, invalid dates, revoked invites, and auth brute-force', async () => {
    const { baseUrl, service } = await startTestServer({ authRateLimitMax: 3 })

    const revokedInvite = service.createInvite({ label: 'Revoked' })
    assert.equal(service.revokeInvite(revokedInvite.code), true)
    const regRevoked = await api(baseUrl, '/api/v1/auth/register', {
      method: 'POST',
      body: { inviteCode: revokedInvite.code, username: 'bob', password: 'password123', deviceId: 'win-1', platform: 'windows' }
    })
    assert.equal(regRevoked.status, 403)

    const validInvite = service.createInvite({ label: 'Valid' })
    const reg = await api(baseUrl, '/api/v1/auth/register', {
      method: 'POST',
      body: { inviteCode: validInvite.code, username: 'charlie', password: 'password123', deviceId: 'win-1', platform: 'windows' }
    })
    assert.equal(reg.status, 201)
    const token = reg.json.token

    // Invalid calendar date (Feb 30) and path traversal note ID are rejected.
    const badDate = await api(baseUrl, '/api/v1/sync/push', {
      method: 'POST',
      token,
      body: {
        deviceId: 'win-1',
        mutations: [{ entityId: 'day:2026-02-30:diary', entityType: 'day_entry', baseRev: 0, deleted: false, payload: { value: 'x' } }]
      }
    })
    assert.equal(badDate.status, 400)

    const badNote = await api(baseUrl, '/api/v1/sync/push', {
      method: 'POST',
      token,
      body: {
        deviceId: 'win-1',
        mutations: [{ entityId: 'note:../secrets', entityType: 'note', baseRev: 0, deleted: false, payload: {} }]
      }
    })
    assert.equal(badNote.status, 400)

    // Rate limit login attempts after 3 failures.
    for (let i = 0; i < 3; i += 1) {
      const attempt = await api(baseUrl, '/api/v1/auth/login', {
        method: 'POST',
        body: { username: 'charlie', password: 'wrongpassword', deviceId: 'win-1', platform: 'windows' }
      })
      assert.equal(attempt.status, 401)
    }
    const limited = await api(baseUrl, '/api/v1/auth/login', {
      method: 'POST',
      body: { username: 'charlie', password: 'wrongpassword', deviceId: 'win-1', platform: 'windows' }
    })
    assert.equal(limited.status, 429)
  })

  it('rejects coerced deleted strings, duplicate entityIds, future baseRev, Windows reserved names, and signals cursor reset on rewind', async () => {
    const { baseUrl, service } = await startTestServer()
    const invite = service.createInvite({ label: 'Hardened' })
    const reg = await api(baseUrl, '/api/v1/auth/register', {
      method: 'POST',
      body: { inviteCode: invite.code, username: 'dave', password: 'password123', deviceId: 'win-dave', platform: 'windows' }
    })
    const token = reg.json.token

    // String "false" for deleted must be rejected (never coerced to true).
    const badDeleted = await api(baseUrl, '/api/v1/sync/push', {
      method: 'POST',
      token,
      body: {
        mutations: [{ entityId: 'sections', entityType: 'sections', baseRev: 0, deleted: 'false', payload: [] }]
      }
    })
    assert.equal(badDeleted.status, 400)
    assert.equal(badDeleted.json.error.code, 'INVALID_DELETED')

    // Windows reserved device name in note ID must be rejected.
    const reservedNote = await api(baseUrl, '/api/v1/sync/push', {
      method: 'POST',
      token,
      body: {
        mutations: [{ entityId: 'note:CON', entityType: 'note', baseRev: 0, deleted: false, payload: {} }]
      }
    })
    assert.equal(reservedNote.status, 400)

    // Duplicate entityId in one push batch is rejected.
    const dupBatch = await api(baseUrl, '/api/v1/sync/push', {
      method: 'POST',
      token,
      body: {
        mutations: [
          { entityId: 'sections', entityType: 'sections', baseRev: 0, deleted: false, payload: [] },
          { entityId: 'sections', entityType: 'sections', baseRev: 0, deleted: false, payload: [] }
        ]
      }
    })
    assert.equal(dupBatch.status, 400)
    assert.equal(dupBatch.json.error.code, 'DUPLICATE_ENTITY_ID')

    // Future baseRev beyond user latestRev returns 409 STALE_CURSOR.
    const futureBase = await api(baseUrl, '/api/v1/sync/push', {
      method: 'POST',
      token,
      body: {
        mutations: [{ entityId: 'sections', entityType: 'sections', baseRev: 99, deleted: false, payload: [] }]
      }
    })
    assert.equal(futureBase.status, 409)
    assert.equal(futureBase.json.error.code, 'STALE_CURSOR')

    // Pull with since > latestRev signals resetRequired and returns all existing entities.
    await api(baseUrl, '/api/v1/sync/push', {
      method: 'POST',
      token,
      body: {
        mutations: [{ entityId: 'sections', entityType: 'sections', baseRev: 0, deleted: false, payload: [{ id: 'diary', name: '日记', type: 'text' }] }]
      }
    })
    const rewindPull = await api(baseUrl, '/api/v1/sync/changes?since=50', { token })
    assert.equal(rewindPull.status, 200)
    assert.equal(rewindPull.json.resetRequired, true)
    assert.equal(rewindPull.json.items.length, 1)
    assert.equal(rewindPull.json.cursorRev, 1)
  })
})

