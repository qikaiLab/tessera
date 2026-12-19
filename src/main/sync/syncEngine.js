import { computeEntityContentHash } from './syncHash.js'
import { applyEntityChanges, normalizeEntityPayload, parseEntityId, scanLocalEntities } from './localSnapshot.js'
import { mergeMetadata, mergeSections, resolveDayEntryConflict, resolveNoteConflict } from './conflictMerge.js'

const PUSH_BATCH_SIZE = 100
const MAX_CONFLICT_RETRIES = 2
const MAX_WRITE_RACE_RETRIES = 2

export function createSyncEngine({
  getDataDir,
  getBackupStore,
  getLocalWriteSeq = () => 0,
  syncStore,
  syncClient,
  onStatusChange = () => {},
  onRemoteApplied = () => {},
  now = () => new Date()
}) {
  let syncing = false
  let rerunRequested = false
  let currentSyncPromise = null
  let sessionEpoch = 0
  let activeAbortController = null

  function buildStatus() {
    const account = syncStore.loadAccount()
    const isSignedIn = Boolean(account.serverUrl && account.token && account.username)
    return {
      isSignedIn,
      syncing,
      serverUrl: account.serverUrl,
      username: account.username,
      deviceId: account.deviceId,
      autoSync: account.autoSync,
      lastSyncedAt: account.lastSyncedAt,
      lastError: account.lastError,
      isPlainHttp: account.serverUrl.startsWith('http://')
    }
  }

  function emitStatus() {
    onStatusChange(buildStatus())
  }

  // Cancels any in-flight sync (used on logout / account switch) so stale responses never touch
  // disk or overwrite the new session's status/errors.
  async function cancelInFlight() {
    sessionEpoch += 1
    rerunRequested = false
    if (activeAbortController) {
      try { activeAbortController.abort() } catch { /* ignore */ }
    }
    if (currentSyncPromise) {
      await currentSyncPromise.catch(() => {})
    }
  }

  function computeDirtyMap(localEntities, stateEntities) {
    const dirty = new Map()
    const allIds = new Set([...localEntities.keys(), ...Object.keys(stateEntities)])

    for (const entityId of allIds) {
      const local = localEntities.get(entityId) || null
      const tracked = stateEntities[entityId] || null

      if (!local) {
        if (tracked && !tracked.deleted) {
          const parsed = parseEntityId(entityId)
          if (parsed) {
            dirty.set(entityId, {
              entityId,
              entityType: parsed.entityType,
              baseRev: tracked.baseRev || 0,
              deleted: true,
              payload: null,
              contentHash: 'DELETED',
              clientUpdatedAt: now().toISOString()
            })
          }
        }
        continue
      }

      if (!tracked || tracked.deleted || tracked.contentHash !== local.contentHash) {
        dirty.set(entityId, {
          entityId,
          entityType: local.entityType,
          baseRev: tracked?.baseRev || 0,
          deleted: false,
          payload: local.payload,
          contentHash: local.contentHash,
          clientUpdatedAt: local.updatedAt || now().toISOString()
        })
      }
    }

    return dirty
  }

  function findSectionMeta(localEntities, sectionId) {
    const sections = localEntities.get('sections')?.payload
    if (!Array.isArray(sections)) return null
    return sections.find(s => s && s.id === sectionId) || null
  }

  function sanitizeRemoteItem(rawItem) {
    if (!rawItem || typeof rawItem !== 'object') return null
    const parsed = parseEntityId(rawItem.entityId)
    if (!parsed) return null
    if (!Number.isSafeInteger(rawItem.rev) || rawItem.rev < 0) return null
    const deleted = Boolean(rawItem.deleted)
    if (deleted) {
      return {
        parsed,
        entityId: rawItem.entityId,
        entityType: parsed.entityType,
        deleted: true,
        payload: null,
        contentHash: 'DELETED',
        serverContentHash: rawItem.contentHash || 'DELETED',
        rev: rawItem.rev,
        clientUpdatedAt: typeof rawItem.clientUpdatedAt === 'string' ? rawItem.clientUpdatedAt : now().toISOString()
      }
    }
    const normalized = normalizeEntityPayload(parsed.entityType, rawItem.payload, {
      noteId: parsed.noteId,
      fallbackTs: typeof rawItem.clientUpdatedAt === 'string' ? rawItem.clientUpdatedAt : now().toISOString()
    })
    if (!normalized) return null
    return {
      parsed,
      entityId: rawItem.entityId,
      entityType: parsed.entityType,
      deleted: false,
      payload: normalized,
      contentHash: computeEntityContentHash(normalized, false),
      serverContentHash: typeof rawItem.contentHash === 'string' ? rawItem.contentHash : computeEntityContentHash(normalized, false),
      rev: rawItem.rev,
      clientUpdatedAt: typeof rawItem.clientUpdatedAt === 'string' ? rawItem.clientUpdatedAt : now().toISOString()
    }
  }

  function resolveConflictForItem({ item, localEntities, stateEntities, dirtyMap, writesToApply, conflictNotes }) {
    const { parsed } = item
    const local = localEntities.get(item.entityId) || null

    if (parsed.entityType === 'sections') {
      if (item.deleted || !Array.isArray(item.payload)) {
        stateEntities.sections = { baseRev: item.rev, contentHash: item.contentHash, deleted: Boolean(item.deleted) }
        const existingDirty = dirtyMap.get('sections')
        if (existingDirty) dirtyMap.set('sections', { ...existingDirty, baseRev: item.rev })
        return
      }
      const merged = mergeSections(local?.payload || [], item.payload, { preferRemote: true })
      const mergedHash = computeEntityContentHash(merged, false)
      writesToApply.push({ entityId: 'sections', deleted: false, payload: merged })
      localEntities.set('sections', {
        entityId: 'sections',
        entityType: 'sections',
        payload: merged,
        contentHash: mergedHash,
        updatedAt: now().toISOString()
      })
      stateEntities.sections = { baseRev: item.rev, contentHash: mergedHash, deleted: false }
      if (mergedHash === item.contentHash) {
        dirtyMap.delete('sections')
      } else {
        dirtyMap.set('sections', {
          entityId: 'sections',
          entityType: 'sections',
          baseRev: item.rev,
          deleted: false,
          payload: merged,
          contentHash: mergedHash,
          clientUpdatedAt: now().toISOString()
        })
      }
      return
    }

    if (parsed.entityType === 'metadata') {
      if (item.deleted || !item.payload) {
        stateEntities.metadata = { baseRev: item.rev, contentHash: item.contentHash, deleted: Boolean(item.deleted) }
        const existingDirty = dirtyMap.get('metadata')
        if (existingDirty) dirtyMap.set('metadata', { ...existingDirty, baseRev: item.rev })
        return
      }
      const merged = mergeMetadata(local?.payload || {}, item.payload, { preferRemote: true })
      const mergedHash = computeEntityContentHash(merged, false)
      writesToApply.push({ entityId: 'metadata', deleted: false, payload: merged })
      localEntities.set('metadata', {
        entityId: 'metadata',
        entityType: 'metadata',
        payload: merged,
        contentHash: mergedHash,
        updatedAt: now().toISOString()
      })
      stateEntities.metadata = { baseRev: item.rev, contentHash: mergedHash, deleted: false }
      if (mergedHash === item.contentHash) {
        dirtyMap.delete('metadata')
      } else {
        dirtyMap.set('metadata', {
          entityId: 'metadata',
          entityType: 'metadata',
          baseRev: item.rev,
          deleted: false,
          payload: merged,
          contentHash: mergedHash,
          clientUpdatedAt: now().toISOString()
        })
      }
      return
    }

    if (parsed.entityType === 'day_entry') {
      const section = findSectionMeta(localEntities, parsed.sectionId)
      const resolved = resolveDayEntryConflict({
        date: parsed.date,
        sectionId: parsed.sectionId,
        section,
        localEntry: local?.payload || null,
        remotePayload: item.payload,
        remoteDeleted: item.deleted,
        remoteUpdatedAt: item.clientUpdatedAt,
        now: () => now().toISOString()
      })
      const winnerHash = computeEntityContentHash(resolved.payload, resolved.deleted)
      if (resolved.winner === 'remote') {
        writesToApply.push({ entityId: item.entityId, deleted: resolved.deleted, payload: resolved.payload })
        if (resolved.deleted) localEntities.delete(item.entityId)
        else localEntities.set(item.entityId, {
          entityId: item.entityId,
          entityType: 'day_entry',
          payload: resolved.payload,
          contentHash: winnerHash,
          updatedAt: resolved.payload.updatedAt || now().toISOString()
        })
        dirtyMap.delete(item.entityId)
        stateEntities[item.entityId] = { baseRev: item.rev, contentHash: winnerHash, deleted: Boolean(resolved.deleted) }
      } else {
        stateEntities[item.entityId] = { baseRev: item.rev, contentHash: item.contentHash, deleted: Boolean(item.deleted) }
        dirtyMap.set(item.entityId, {
          entityId: item.entityId,
          entityType: 'day_entry',
          baseRev: item.rev,
          deleted: resolved.deleted,
          payload: resolved.payload,
          contentHash: winnerHash,
          clientUpdatedAt: resolved.payload?.updatedAt || now().toISOString()
        })
      }

      if (resolved.conflictNote) {
        const noteEntityId = `note:${resolved.conflictNote.id}`
        const noteHash = computeEntityContentHash(resolved.conflictNote, false)
        writesToApply.push({ entityId: noteEntityId, deleted: false, payload: resolved.conflictNote })
        localEntities.set(noteEntityId, {
          entityId: noteEntityId,
          entityType: 'note',
          payload: resolved.conflictNote,
          contentHash: noteHash,
          updatedAt: resolved.conflictNote.updatedAt
        })
        dirtyMap.set(noteEntityId, {
          entityId: noteEntityId,
          entityType: 'note',
          baseRev: 0,
          deleted: false,
          payload: resolved.conflictNote,
          contentHash: noteHash,
          clientUpdatedAt: resolved.conflictNote.updatedAt
        })
        conflictNotes.push(resolved.conflictNote.title)
      }
      return
    }

    if (parsed.entityType === 'note') {
      const resolved = resolveNoteConflict({
        localNote: local?.payload || null,
        remoteNote: item.payload,
        remoteDeleted: item.deleted,
        remoteUpdatedAt: item.clientUpdatedAt,
        now: () => now().toISOString()
      })
      const winnerHash = computeEntityContentHash(resolved.payload, resolved.deleted)
      if (resolved.winner === 'remote') {
        writesToApply.push({ entityId: item.entityId, deleted: resolved.deleted, payload: resolved.payload })
        if (resolved.deleted) localEntities.delete(item.entityId)
        else localEntities.set(item.entityId, {
          entityId: item.entityId,
          entityType: 'note',
          payload: resolved.payload,
          contentHash: winnerHash,
          updatedAt: resolved.payload.updatedAt || now().toISOString()
        })
        dirtyMap.delete(item.entityId)
        stateEntities[item.entityId] = { baseRev: item.rev, contentHash: winnerHash, deleted: Boolean(resolved.deleted) }
      } else {
        stateEntities[item.entityId] = { baseRev: item.rev, contentHash: item.contentHash, deleted: Boolean(item.deleted) }
        dirtyMap.set(item.entityId, {
          entityId: item.entityId,
          entityType: 'note',
          baseRev: item.rev,
          deleted: resolved.deleted,
          payload: resolved.payload,
          contentHash: winnerHash,
          clientUpdatedAt: resolved.payload?.updatedAt || now().toISOString()
        })
      }

      if (resolved.conflictNote) {
        const noteEntityId = `note:${resolved.conflictNote.id}`
        const noteHash = computeEntityContentHash(resolved.conflictNote, false)
        writesToApply.push({ entityId: noteEntityId, deleted: false, payload: resolved.conflictNote })
        localEntities.set(noteEntityId, {
          entityId: noteEntityId,
          entityType: 'note',
          payload: resolved.conflictNote,
          contentHash: noteHash,
          updatedAt: resolved.conflictNote.updatedAt
        })
        dirtyMap.set(noteEntityId, {
          entityId: noteEntityId,
          entityType: 'note',
          baseRev: 0,
          deleted: false,
          payload: resolved.conflictNote,
          contentHash: noteHash,
          clientUpdatedAt: resolved.conflictNote.updatedAt
        })
        conflictNotes.push(resolved.conflictNote.title)
      }
    }
  }

  async function executeSingleSync(epoch, signal) {
    const assertActive = () => {
      if (epoch !== sessionEpoch || signal.aborted) {
        throw Object.assign(new Error('同步已取消'), { code: 'ABORTED' })
      }
    }

    const account = syncStore.loadAccount()
    if (!account.serverUrl || !account.token || !account.username) {
      return { ok: false, skipped: true, error: '尚未登录同步账号' }
    }

    const dataDir = getDataDir()
    const backupStore = getBackupStore()
    if (!dataDir || !backupStore) {
      return { ok: false, error: '数据目录尚未初始化' }
    }

    let state = syncStore.loadSyncState(dataDir, account.serverUrl, account.username)
    let stateEntities = { ...state.entities }
    let lastPulledRev = state.lastPulledRev || 0

    // Pull all remote pages first (read-only HTTP), so we have complete remote state (including
    // sections from later pages) before reading/reconciling local files.
    const pulledRawItems = []
    let resetRequired = false
    let since = lastPulledRev
    let nextCursorRev = lastPulledRev
    let hasMore = true
    let safetyPages = 0

    while (hasMore && safetyPages < 200) {
      assertActive()
      safetyPages += 1
      const res = await syncClient.pullChanges(account.serverUrl, account.token, { since, limit: 500, signal })
      assertActive()
      if (!Number.isSafeInteger(res.cursorRev) || res.cursorRev < 0) {
        throw new Error('同步服务端返回了无效的游标版本号')
      }
      if (res.resetRequired) {
        resetRequired = true
        nextCursorRev = 0
      }
      for (const rawItem of res.items || []) {
        const sanitized = sanitizeRemoteItem(rawItem)
        if (sanitized) pulledRawItems.push(sanitized)
      }
      since = res.cursorRev
      nextCursorRev = Math.max(nextCursorRev, res.cursorRev)
      hasMore = Boolean(res.hasMore)
    }

    // Reconcile local files with pulled remote items; retry cleanly if a local IPC write happened
    // during our local scan so we never clobber an in-flight user save.
    let localEntities
    let dirtyMap
    let writesToApply
    let conflictNotes
    let pulledCount = 0
    let pushedCount = 0
    const allChangedAreas = new Set()

    for (let raceAttempt = 0; raceAttempt <= MAX_WRITE_RACE_RETRIES; raceAttempt += 1) {
      assertActive()
      const writeSeqBefore = getLocalWriteSeq()
      stateEntities = resetRequired ? {} : { ...state.entities }
      localEntities = await scanLocalEntities(dataDir)
      dirtyMap = computeDirtyMap(localEntities, stateEntities)
      writesToApply = []
      conflictNotes = []
      pulledCount = 0

      // Sort pulled items so `sections` is always reconciled first across all pages.
      const orderedItems = [...pulledRawItems].sort((a, b) => {
        if (a.entityId === 'sections' && b.entityId !== 'sections') return -1
        if (b.entityId === 'sections' && a.entityId !== 'sections') return 1
        return a.rev - b.rev
      })

      for (const item of orderedItems) {
        const dirty = dirtyMap.get(item.entityId)
        if (!dirty) {
          writesToApply.push({
            entityId: item.entityId,
            deleted: item.deleted,
            payload: item.payload
          })
          if (item.deleted) localEntities.delete(item.entityId)
          else localEntities.set(item.entityId, {
            entityId: item.entityId,
            entityType: item.entityType,
            payload: item.payload,
            contentHash: item.contentHash,
            updatedAt: item.clientUpdatedAt
          })
          stateEntities[item.entityId] = {
            baseRev: item.rev,
            contentHash: item.contentHash,
            deleted: item.deleted
          }
          pulledCount += 1
        } else if (dirty.deleted === item.deleted && dirty.contentHash === item.contentHash) {
          stateEntities[item.entityId] = {
            baseRev: item.rev,
            contentHash: item.contentHash,
            deleted: item.deleted
          }
          dirtyMap.delete(item.entityId)
        } else {
          resolveConflictForItem({
            item,
            localEntities,
            stateEntities,
            dirtyMap,
            writesToApply,
            conflictNotes
          })
          pulledCount += 1
        }
      }

      if (getLocalWriteSeq() !== writeSeqBefore && raceAttempt < MAX_WRITE_RACE_RETRIES) {
        continue
      }

      assertActive()
      const phase1Result = await applyEntityChanges(dataDir, backupStore, writesToApply)
      for (const area of phase1Result.changedAreas) allChangedAreas.add(area)
      lastPulledRev = nextCursorRev

      // Persist Phase 1 cursor & state immediately so a Phase 2 network error NEVER causes
      // duplicate conflict copy notes on retry!
      syncStore.saveSyncState(dataDir, account.serverUrl, account.username, {
        lastPulledRev,
        entities: stateEntities
      })

      if (phase1Result.changedAreas.size > 0 || conflictNotes.length > 0) {
        onRemoteApplied({
          changedAreas: [...phase1Result.changedAreas],
          conflictNotes: [...conflictNotes],
          pulledCount,
          pushedCount: 0,
          syncedAt: now().toISOString()
        })
      }
      break
    }

    // Phase 2: Push remaining local dirty mutations (with bounded retry on racing conflicts).
    const allConflictNotes = [...conflictNotes]
    let attempt = 0
    while (dirtyMap.size > 0 && attempt <= MAX_CONFLICT_RETRIES) {
      assertActive()
      attempt += 1
      const retryWrites = []
      const retryConflicts = []
      let hadConflicts = false
      const pendingList = [...dirtyMap.values()]

      for (let i = 0; i < pendingList.length; i += PUSH_BATCH_SIZE) {
        assertActive()
        const batch = pendingList.slice(i, i + PUSH_BATCH_SIZE)
        const payloadBatch = batch.map(m => ({
          entityId: m.entityId,
          entityType: m.entityType,
          baseRev: m.baseRev,
          deleted: m.deleted,
          payload: m.payload,
          clientUpdatedAt: m.clientUpdatedAt
        }))

        const pushRes = await syncClient.pushMutations(account.serverUrl, account.token, {
          deviceId: account.deviceId,
          mutations: payloadBatch,
          signal
        })
        assertActive()

        let batchAllClean = true
        for (const result of pushRes.results || []) {
          const original = dirtyMap.get(result.entityId)
          if (!original) continue
          if (result.status === 'applied') {
            stateEntities[result.entityId] = {
              baseRev: result.rev,
              contentHash: original.contentHash,
              deleted: original.deleted
            }
            dirtyMap.delete(result.entityId)
            pushedCount += 1
          } else if (result.status === 'conflict' && result.serverItem) {
            batchAllClean = false
            hadConflicts = true
            const sanitized = sanitizeRemoteItem(result.serverItem)
            if (sanitized) {
              resolveConflictForItem({
                item: sanitized,
                localEntities,
                stateEntities,
                dirtyMap,
                writesToApply: retryWrites,
                conflictNotes: retryConflicts
              })
              pulledCount += 1
            }
          }
        }

        if (batchAllClean && Number.isSafeInteger(pushRes.latestRev)) {
          const appliedRevs = (pushRes.results || [])
            .filter(r => r.status === 'applied' && !r.idempotent)
            .map(r => r.rev)
          if (appliedRevs.length > 0) {
            const minNewRev = Math.min(...appliedRevs)
            const maxNewRev = Math.max(...appliedRevs)
            if (minNewRev === lastPulledRev + 1 && maxNewRev === pushRes.latestRev) {
              lastPulledRev = pushRes.latestRev
            }
          }
        }

        // Persist progress after each batch.
        syncStore.saveSyncState(dataDir, account.serverUrl, account.username, {
          lastPulledRev,
          entities: stateEntities
        })
      }

      if (retryWrites.length > 0) {
        assertActive()
        const retryResult = await applyEntityChanges(dataDir, backupStore, retryWrites)
        for (const area of retryResult.changedAreas) allChangedAreas.add(area)
        allConflictNotes.push(...retryConflicts)
        syncStore.saveSyncState(dataDir, account.serverUrl, account.username, {
          lastPulledRev,
          entities: stateEntities
        })
        if (retryResult.changedAreas.size > 0 || retryConflicts.length > 0) {
          onRemoteApplied({
            changedAreas: [...retryResult.changedAreas],
            conflictNotes: retryConflicts,
            pulledCount,
            pushedCount,
            syncedAt: now().toISOString()
          })
        }
      }

      if (!hadConflicts) break
    }

    assertActive()
    const finishedAt = now().toISOString()
    syncStore.saveAccount({
      lastSyncedAt: finishedAt,
      lastError: null
    })

    return {
      ok: true,
      pulledCount,
      pushedCount,
      conflictNotes: allConflictNotes,
      changedAreas: [...allChangedAreas],
      syncedAt: finishedAt
    }
  }

  async function syncNow() {
    if (syncing) {
      rerunRequested = true
      return currentSyncPromise
    }

    const epoch = sessionEpoch
    const abortController = new AbortController()
    activeAbortController = abortController
    syncing = true
    emitStatus()

    currentSyncPromise = (async () => {
      let lastResult = { ok: true, pulledCount: 0, pushedCount: 0, conflictNotes: [], changedAreas: [] }
      try {
        do {
          rerunRequested = false
          lastResult = await executeSingleSync(epoch, abortController.signal)
        } while (rerunRequested && lastResult.ok && epoch === sessionEpoch)
        return lastResult
      } catch (error) {
        if (error?.code === 'ABORTED' || epoch !== sessionEpoch) {
          return { ok: false, aborted: true, error: '同步已取消', code: 'ABORTED' }
        }
        const message = error?.message || '同步失败'
        syncStore.saveAccount({ lastError: message })
        return { ok: false, error: message, code: error?.code || 'SYNC_ERROR' }
      } finally {
        if (activeAbortController === abortController) activeAbortController = null
        syncing = false
        currentSyncPromise = null
        emitStatus()
      }
    })()

    return currentSyncPromise
  }

  return {
    getStatus: buildStatus,
    syncNow,
    cancelInFlight
  }
}
