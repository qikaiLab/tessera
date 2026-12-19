import { app, ipcMain, safeStorage } from 'electron'
import { appState, automaticBackup } from '../appState.js'
import { createSyncClient, normalizeServerUrl } from '../sync/syncClient.js'
import { createSyncEngine } from '../sync/syncEngine.js'
import { createSyncStore } from '../sync/syncStore.js'
import { attempt } from './attempt.js'

const DEBOUNCE_SYNC_MS = 4000
const POLL_INTERVAL_MS = 90_000
const FOCUS_THROTTLE_MS = 30_000

let storeInstance = null
let engineInstance = null
const clientInstance = createSyncClient()

let debounceTimer = null
let pollTimer = null
let lastFocusSyncAt = 0
let localWriteSeq = 0

function createTokenCrypto() {
  const canEncrypt = () => {
    try {
      return Boolean(safeStorage && safeStorage.isEncryptionAvailable())
    } catch {
      return false
    }
  }
  return {
    encryptToken: (plain) => {
      if (!canEncrypt()) throw new Error('safeStorage unavailable')
      return safeStorage.encryptString(plain).toString('base64')
    },
    decryptToken: (encoded) => {
      if (!canEncrypt()) throw new Error('safeStorage unavailable')
      return safeStorage.decryptString(Buffer.from(encoded, 'base64'))
    }
  }
}

function sendToWindow(channel, payload) {
  const win = appState.mainWindow
  if (win && !win.isDestroyed()) {
    win.webContents.send(channel, payload)
  }
}

function getStore() {
  if (!storeInstance) {
    storeInstance = createSyncStore(app.getPath('userData'), createTokenCrypto())
  }
  return storeInstance
}

function getEngine() {
  if (!engineInstance) {
    engineInstance = createSyncEngine({
      getDataDir: () => appState.dataDir,
      getBackupStore: () => (appState.dataDir ? automaticBackup() : null),
      getLocalWriteSeq: () => localWriteSeq,
      syncStore: getStore(),
      syncClient: clientInstance,
      onStatusChange: (status) => sendToWindow('sync:status-change', status),
      onRemoteApplied: (summary) => sendToWindow('sync:remote-applied', summary)
    })
  }
  return engineInstance
}

function isAutoSyncActive() {
  if (!appState.dataDir) return false
  const status = getEngine().getStatus()
  return status.isSignedIn && status.autoSync
}

export function refreshSyncPolling() {
  if (pollTimer) {
    clearInterval(pollTimer)
    pollTimer = null
  }
  if (!isAutoSyncActive()) return
  pollTimer = setInterval(() => {
    if (!isAutoSyncActive()) return
    getEngine().syncNow().catch(() => {})
  }, POLL_INTERVAL_MS)
  pollTimer.unref?.()
}

export function stopSyncTimers() {
  if (debounceTimer) {
    clearTimeout(debounceTimer)
    debounceTimer = null
  }
  if (pollTimer) {
    clearInterval(pollTimer)
    pollTimer = null
  }
}

export function scheduleAutoSync() {
  localWriteSeq += 1
  if (!isAutoSyncActive()) return
  if (debounceTimer) clearTimeout(debounceTimer)
  debounceTimer = setTimeout(() => {
    debounceTimer = null
    if (!isAutoSyncActive()) return
    getEngine().syncNow().catch(() => {})
  }, DEBOUNCE_SYNC_MS)
  debounceTimer.unref?.()
}

export function triggerFocusSync() {
  if (!isAutoSyncActive()) return
  const now = Date.now()
  if (now - lastFocusSyncAt < FOCUS_THROTTLE_MS) return
  lastFocusSyncAt = now
  getEngine().syncNow().catch(() => {})
}

export function registerSyncIpc() {
  app.on('before-quit', stopSyncTimers)

  ipcMain.handle('sync:getStatus', () => {
    const status = getEngine().getStatus()
    refreshSyncPolling()
    return status
  })

  ipcMain.handle('sync:testConnection', (_, serverUrl) => attempt(async () => {
    const normalized = normalizeServerUrl(serverUrl)
    const health = await clientInstance.health(normalized)
    return { serverUrl: normalized, protocolVersion: health.protocolVersion, serverTime: health.serverTime }
  }))

  ipcMain.handle('sync:register', (_, payload) => attempt(async () => {
    await getEngine().cancelInFlight()
    stopSyncTimers()
    const store = getStore()
    const account = store.loadAccount()
    const serverUrl = normalizeServerUrl(payload?.serverUrl)
    const result = await clientInstance.register(serverUrl, {
      inviteCode: String(payload?.inviteCode ?? ''),
      username: String(payload?.username ?? ''),
      password: String(payload?.password ?? ''),
      deviceId: account.deviceId,
      deviceName: account.deviceName,
      platform: 'windows'
    })
    store.saveAccount({
      serverUrl,
      username: result.user.username,
      userId: result.user.id,
      token: result.token,
      lastError: null
    })
    refreshSyncPolling()
    const status = getEngine().getStatus()
    sendToWindow('sync:status-change', status)
    const syncResult = await getEngine().syncNow()
    return { status: getEngine().getStatus(), syncResult }
  }))

  ipcMain.handle('sync:login', (_, payload) => attempt(async () => {
    await getEngine().cancelInFlight()
    stopSyncTimers()
    const store = getStore()
    const account = store.loadAccount()
    const serverUrl = normalizeServerUrl(payload?.serverUrl)
    const result = await clientInstance.login(serverUrl, {
      username: String(payload?.username ?? ''),
      password: String(payload?.password ?? ''),
      deviceId: account.deviceId,
      deviceName: account.deviceName,
      platform: 'windows'
    })
    store.saveAccount({
      serverUrl,
      username: result.user.username,
      userId: result.user.id,
      token: result.token,
      lastError: null
    })
    refreshSyncPolling()
    const status = getEngine().getStatus()
    sendToWindow('sync:status-change', status)
    const syncResult = await getEngine().syncNow()
    return { status: getEngine().getStatus(), syncResult }
  }))

  ipcMain.handle('sync:logout', () => attempt(async () => {
    stopSyncTimers()
    await getEngine().cancelInFlight()
    const store = getStore()
    const account = store.loadAccount()
    if (account.serverUrl && account.token) {
      await clientInstance.logout(account.serverUrl, account.token).catch(() => {})
    }
    store.clearSession()
    const status = getEngine().getStatus()
    sendToWindow('sync:status-change', status)
    return { status }
  }))

  ipcMain.handle('sync:setAutoSync', (_, enabled) => attempt(async () => {
    getStore().saveAccount({ autoSync: Boolean(enabled) })
    refreshSyncPolling()
    const status = getEngine().getStatus()
    sendToWindow('sync:status-change', status)
    return { status }
  }))

  ipcMain.handle('sync:syncNow', () => attempt(async () => {
    const result = await getEngine().syncNow()
    if (!result.ok && !result.skipped && !result.aborted) {
      throw new Error(result.error || '同步失败')
    }
    return { status: getEngine().getStatus(), result }
  }))
}
