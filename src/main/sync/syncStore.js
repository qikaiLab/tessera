import fs from 'node:fs'
import path from 'node:path'
import os from 'node:os'
import { randomUUID } from 'node:crypto'
import { readConfigFile, writeConfigFile } from '../configStore.js'
import { sha256Hex } from './syncHash.js'

// Sync credentials and sync cursors live inside Electron's userData directory (never inside
// dataDir), so user ZIP exports/backups never include bearer tokens and switching dataDir keeps
// each folder's sync cursor isolated.

function defaultDeviceName() {
  try {
    return `${os.hostname() || 'Windows'} (Tessera)`
  } catch {
    return 'Windows (Tessera)'
  }
}

// Atomic write without keeping a .bak copy of credential files (a .bak could resurrect a logged-out
// bearer token if sync-account.json were ever removed or damaged).
function writeAccountAtomic(filePath, data) {
  const dir = path.dirname(filePath)
  fs.mkdirSync(dir, { recursive: true })
  const tmp = `${filePath}.tmp`
  fs.writeFileSync(tmp, JSON.stringify(data, null, 2), { encoding: 'utf8', mode: 0o600 })
  fs.renameSync(tmp, filePath)
  try { fs.chmodSync(filePath, 0o600) } catch { /* Windows ignores POSIX chmod */ }
  // Always clean up any legacy .bak file so revoked tokens never linger on disk.
  try { fs.unlinkSync(`${filePath}.bak`) } catch { /* ignore */ }
}

function readAccountStrict(filePath) {
  try {
    if (!fs.existsSync(filePath)) return {}
    const parsed = JSON.parse(fs.readFileSync(filePath, 'utf8'))
    return parsed && typeof parsed === 'object' && !Array.isArray(parsed) ? parsed : {}
  } catch {
    return {}
  }
}

export function createSyncStore(userDataDir, { encryptToken, decryptToken, platform = process.platform } = {}) {
  const accountPath = path.join(userDataDir, 'sync-account.json')
  const stateDir = path.join(userDataDir, 'sync-state')

  function ensureDeviceId(raw) {
    if (typeof raw.deviceId === 'string' && /^[a-zA-Z0-9_.-]{4,64}$/.test(raw.deviceId)) {
      return raw.deviceId
    }
    return `win-${randomUUID()}`
  }

  function loadAccount() {
    const raw = readAccountStrict(accountPath)
    const deviceId = ensureDeviceId(raw)
    let token = ''
    let decryptFailed = false
    if (typeof raw.encryptedToken === 'string' && raw.encryptedToken) {
      if (decryptToken) {
        try {
          token = decryptToken(raw.encryptedToken)
        } catch {
          token = ''
          decryptFailed = true
        }
      } else {
        decryptFailed = true
      }
    } else if (typeof raw.token === 'string') {
      token = raw.token
    }

    return {
      deviceId,
      deviceName: typeof raw.deviceName === 'string' && raw.deviceName.trim() ? raw.deviceName : defaultDeviceName(),
      serverUrl: typeof raw.serverUrl === 'string' ? raw.serverUrl : '',
      username: typeof raw.username === 'string' ? raw.username : '',
      userId: Number.isInteger(raw.userId) ? raw.userId : null,
      token,
      decryptFailed,
      autoSync: raw.autoSync !== false,
      lastSyncedAt: typeof raw.lastSyncedAt === 'string' ? raw.lastSyncedAt : null,
      lastError: typeof raw.lastError === 'string' ? raw.lastError : null
    }
  }

  function saveAccount(next) {
    const prev = readAccountStrict(accountPath)
    const deviceId = ensureDeviceId({ ...prev, ...next })
    const toPersist = {
      deviceId,
      deviceName: next.deviceName || prev.deviceName || defaultDeviceName(),
      serverUrl: next.serverUrl ?? prev.serverUrl ?? '',
      username: next.username ?? prev.username ?? '',
      userId: next.userId !== undefined ? next.userId : (prev.userId ?? null),
      autoSync: next.autoSync !== undefined ? Boolean(next.autoSync) : (prev.autoSync !== false),
      lastSyncedAt: next.lastSyncedAt !== undefined ? next.lastSyncedAt : (prev.lastSyncedAt ?? null),
      lastError: next.lastError !== undefined ? next.lastError : (prev.lastError ?? null)
    }

    if (next.token === undefined) {
      // Preserve existing token blob untouched (even if safeStorage transiently failed to decrypt).
      if (typeof prev.encryptedToken === 'string' && prev.encryptedToken) {
        toPersist.encryptedToken = prev.encryptedToken
      } else if (typeof prev.token === 'string' && prev.token) {
        toPersist.token = prev.token
      }
    } else if (next.token) {
      if (encryptToken) {
        try {
          toPersist.encryptedToken = encryptToken(next.token)
        } catch {
          toPersist.token = next.token
        }
      } else {
        toPersist.token = next.token
      }
    }

    writeAccountAtomic(accountPath, toPersist)
    return loadAccount()
  }

  function clearSession() {
    const current = loadAccount()
    return saveAccount({
      ...current,
      token: '',
      username: '',
      userId: null,
      lastError: null
    })
  }

  function stateFileFor(dataDir, serverUrl, username) {
    const resolved = path.resolve(dataDir)
    const normalizedDir = platform === 'win32' ? resolved.toLowerCase() : resolved
    const scopeKey = sha256Hex(`${normalizedDir}|${serverUrl}|${username.toLowerCase()}`).slice(0, 24)
    return path.join(stateDir, `${scopeKey}.json`)
  }

  function loadSyncState(dataDir, serverUrl, username) {
    if (!dataDir || !serverUrl || !username) return { lastPulledRev: 0, entities: {} }
    const file = stateFileFor(dataDir, serverUrl, username)
    const raw = readConfigFile(file)
    const lastPulledRev = Number.isSafeInteger(raw.lastPulledRev) && raw.lastPulledRev >= 0 ? raw.lastPulledRev : 0
    const entities = raw.entities && typeof raw.entities === 'object' && !Array.isArray(raw.entities) ? raw.entities : {}
    return { lastPulledRev, entities }
  }

  function saveSyncState(dataDir, serverUrl, username, state) {
    if (!dataDir || !serverUrl || !username) return
    fs.mkdirSync(stateDir, { recursive: true })
    const file = stateFileFor(dataDir, serverUrl, username)
    writeConfigFile(file, {
      lastPulledRev: state.lastPulledRev || 0,
      entities: state.entities || {}
    })
  }

  return {
    loadAccount,
    saveAccount,
    clearSession,
    loadSyncState,
    saveSyncState
  }
}
