package com.tessera.mobile.data

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import java.time.Instant

data class SyncSummary(
    val ok: Boolean,
    val skipped: Boolean = false,
    val pulledCount: Int = 0,
    val pushedCount: Int = 0,
    val conflictNotes: List<String> = emptyList(),
    val error: String? = null
)

/**
 * Two-phase incremental sync engine matching Windows `src/main/sync/syncEngine.js`:
 * 1. Pull all remote changes since cursor (clearing partial pages on `resetRequired` and
 *    deduplicating multi-page updates by highest `rev`).
 * 2. Reconcile against fresh local SQLite state (using raw JSON for sections/metadata to keep
 *    100% hash parity with Windows, guarded by `writeSeq` against concurrent user edits) and
 *    persist Phase 1 cursor immediately so retries never duplicate conflict copies.
 * 3. Push remaining dirty local mutations in batches with epoch checks and fresh local re-reads
 *    on conflict retries.
 */
class SyncEngine(
    private val store: TesseraLocalStore,
    private val api: SyncApiClient,
    private val nowIso: () -> String = { Instant.now().toString() }
) {
    private val mutex = Mutex()
    @Volatile
    private var epoch: Long = 0L

    fun cancelAndReset() {
        epoch += 1L
        api.cancelAll()
    }

    private data class LocalEntity(
        val entityId: String,
        val entityType: String,
        val payload: JsonElement,
        val contentHash: String,
        val updatedAt: String
    )

    private data class DirtyMutation(
        val entityId: String,
        val entityType: String,
        val baseRev: Long,
        val deleted: Boolean,
        val payload: JsonElement?,
        val contentHash: String,
        val clientUpdatedAt: String
    )

    private fun scopeKeyFor(account: SyncAccount): String {
        return CanonicalHash.sha256Hex("${account.serverUrl}|${account.username.lowercase()}").take(24)
    }

    private fun scanLocalEntities(): MutableMap<String, LocalEntity> {
        val map = linkedMapOf<String, LocalEntity>()

        store.getRawSectionsElement()?.let { sectionsEl ->
            map["sections"] = LocalEntity(
                entityId = "sections",
                entityType = "sections",
                payload = sectionsEl,
                contentHash = CanonicalHash.computeEntityContentHash(sectionsEl, false),
                updatedAt = FALLBACK_EPOCH
            )
        }

        store.getRawMetadataElement()?.let { metaEl ->
            map["metadata"] = LocalEntity(
                entityId = "metadata",
                entityType = "metadata",
                payload = metaEl,
                contentHash = CanonicalHash.computeEntityContentHash(metaEl, false),
                updatedAt = FALLBACK_EPOCH
            )
        }

        for (entry in store.getAllDayEntries()) {
            if (TiptapDocument.isEntryValueEmpty(entry.value)) continue
            if (!isValidDayEntityId(entry.entityId)) continue
            val payloadObj = DayEntryPayload(value = entry.value, updatedAt = entry.updatedAt.ifBlank { FALLBACK_EPOCH })
            val el = TesseraJson.encodeToJsonElement(DayEntryPayload.serializer(), payloadObj)
            map[entry.entityId] = LocalEntity(
                entityId = entry.entityId,
                entityType = "day_entry",
                payload = el,
                contentHash = CanonicalHash.computeEntityContentHash(el, false),
                updatedAt = payloadObj.updatedAt
            )
        }

        for (note in store.getNotes()) {
            if (!isValidNoteEntityId(note.entityId)) continue
            val el = TesseraJson.encodeToJsonElement(NoteItem.serializer(), note)
            map[note.entityId] = LocalEntity(
                entityId = note.entityId,
                entityType = "note",
                payload = el,
                contentHash = CanonicalHash.computeEntityContentHash(el, false),
                updatedAt = note.updatedAt.ifBlank { FALLBACK_EPOCH }
            )
        }

        return map
    }

    private fun readFreshLocalEntity(entityId: String): LocalEntity? {
        return when {
            entityId == "sections" -> store.getRawSectionsElement()?.let {
                LocalEntity("sections", "sections", it, CanonicalHash.computeEntityContentHash(it, false), FALLBACK_EPOCH)
            }
            entityId == "metadata" -> store.getRawMetadataElement()?.let {
                LocalEntity("metadata", "metadata", it, CanonicalHash.computeEntityContentHash(it, false), FALLBACK_EPOCH)
            }
            entityId.startsWith("day:") -> {
                val (date, sectionId) = parseDayEntityId(entityId) ?: return null
                val entry = store.getDayEntry(date, sectionId) ?: return null
                if (TiptapDocument.isEntryValueEmpty(entry.value)) return null
                val payload = DayEntryPayload(entry.value, entry.updatedAt.ifBlank { FALLBACK_EPOCH })
                val el = TesseraJson.encodeToJsonElement(DayEntryPayload.serializer(), payload)
                LocalEntity(entityId, "day_entry", el, CanonicalHash.computeEntityContentHash(el, false), payload.updatedAt)
            }
            entityId.startsWith("note:") -> {
                val noteId = parseNoteEntityId(entityId) ?: return null
                val note = store.getNote(noteId) ?: return null
                val el = TesseraJson.encodeToJsonElement(NoteItem.serializer(), note)
                LocalEntity(entityId, "note", el, CanonicalHash.computeEntityContentHash(el, false), note.updatedAt.ifBlank { FALLBACK_EPOCH })
            }
            else -> null
        }
    }

    private fun computeDirty(
        localEntities: Map<String, LocalEntity>,
        tracked: Map<String, SyncTrackedEntity>
    ): MutableMap<String, DirtyMutation> {
        val dirty = linkedMapOf<String, DirtyMutation>()
        val allIds = linkedSetOf<String>().apply {
            addAll(localEntities.keys)
            addAll(tracked.keys)
        }

        for (entityId in allIds) {
            val local = localEntities[entityId]
            val prev = tracked[entityId]

            if (local == null) {
                if (prev != null && !prev.deleted) {
                    val type = entityTypeOf(entityId) ?: continue
                    dirty[entityId] = DirtyMutation(
                        entityId = entityId,
                        entityType = type,
                        baseRev = prev.baseRev,
                        deleted = true,
                        payload = null,
                        contentHash = "DELETED",
                        clientUpdatedAt = nowIso()
                    )
                }
                continue
            }

            if (prev == null || prev.deleted || prev.contentHash != local.contentHash) {
                dirty[entityId] = DirtyMutation(
                    entityId = entityId,
                    entityType = local.entityType,
                    baseRev = prev?.baseRev ?: 0L,
                    deleted = false,
                    payload = local.payload,
                    contentHash = local.contentHash,
                    clientUpdatedAt = local.updatedAt
                )
            }
        }
        return dirty
    }

    /**
     * Applies a single validated entity safely to SQLite and returns the stored canonical hash
     * (or null if payload was malformed and skipped).
     */
    private fun applySingleToStore(entityId: String, deleted: Boolean, payload: JsonElement?): String? {
        return runCatching {
            when {
                entityId == "sections" -> {
                    if (!deleted && payload is JsonArray) {
                        store.saveSectionsRaw(payload, nowIso())
                        CanonicalHash.computeEntityContentHash(payload, false)
                    } else "DELETED"
                }
                entityId == "metadata" -> {
                    if (!deleted && payload is JsonObject) {
                        store.saveMetadataRaw(payload, nowIso())
                        CanonicalHash.computeEntityContentHash(payload, false)
                    } else "DELETED"
                }
                entityId.startsWith("day:") -> {
                    val parsed = parseDayEntityId(entityId) ?: return null
                    if (deleted || payload !is JsonObject) {
                        store.deleteDayEntry(parsed.first, parsed.second)
                        "DELETED"
                    } else {
                        val entry = TesseraJson.decodeFromJsonElement(DayEntryPayload.serializer(), payload)
                        val normalized = entry.copy(updatedAt = entry.updatedAt.ifBlank { nowIso() })
                        store.upsertDayEntry(parsed.first, parsed.second, normalized.value, normalized.updatedAt)
                        val storedEl = TesseraJson.encodeToJsonElement(DayEntryPayload.serializer(), normalized)
                        CanonicalHash.computeEntityContentHash(storedEl, false)
                    }
                }
                entityId.startsWith("note:") -> {
                    val noteId = parseNoteEntityId(entityId) ?: return null
                    if (deleted || payload !is JsonObject) {
                        store.deleteNote(noteId)
                        "DELETED"
                    } else {
                        val decoded = TesseraJson.decodeFromJsonElement(NoteItem.serializer(), payload)
                        val ts = nowIso()
                        val normalized = decoded.copy(
                            id = noteId,
                            createdAt = decoded.createdAt.ifBlank { ts },
                            updatedAt = decoded.updatedAt.ifBlank { ts },
                            fontSize = decoded.fontSize.coerceIn(12, 24)
                        )
                        store.upsertNote(normalized)
                        val storedEl = TesseraJson.encodeToJsonElement(NoteItem.serializer(), normalized)
                        CanonicalHash.computeEntityContentHash(storedEl, false)
                    }
                }
                else -> null
            }
        }.getOrNull()
    }

    private fun resolveConflict(
        item: RemoteSyncItem,
        localEntities: MutableMap<String, LocalEntity>,
        tracked: MutableMap<String, SyncTrackedEntity>,
        dirty: MutableMap<String, DirtyMutation>,
        conflictNotes: MutableList<String>,
        refreshLocalFromStore: Boolean = false
    ) {
        val entityId = item.entityId
        val local = if (refreshLocalFromStore) {
            readFreshLocalEntity(entityId).also { fresh ->
                if (fresh != null) localEntities[entityId] = fresh else localEntities.remove(entityId)
            }
        } else {
            localEntities[entityId]
        }

        when {
            entityId == "sections" -> {
                val remoteHash = CanonicalHash.computeEntityContentHash(item.payload, item.deleted)
                if (item.deleted || item.payload !is JsonArray) {
                    tracked["sections"] = SyncTrackedEntity("sections", item.rev, remoteHash, item.deleted)
                    dirty["sections"]?.let { dirty["sections"] = it.copy(baseRev = item.rev) }
                    return
                }
                val merged = ConflictMerger.mergeSectionsRaw(local?.payload as? JsonArray, item.payload, preferRemote = true)
                val mergedHash = CanonicalHash.computeEntityContentHash(merged, false)
                store.saveSectionsRaw(merged, nowIso())
                localEntities["sections"] = LocalEntity("sections", "sections", merged, mergedHash, nowIso())
                if (mergedHash == remoteHash) {
                    tracked["sections"] = SyncTrackedEntity("sections", item.rev, mergedHash, false)
                    dirty.remove("sections")
                } else {
                    // Keep remoteHash in tracked so if Phase 2 fails, next sync still pushes the merge.
                    tracked["sections"] = SyncTrackedEntity("sections", item.rev, remoteHash, false)
                    dirty["sections"] = DirtyMutation("sections", "sections", item.rev, false, merged, mergedHash, nowIso())
                }
            }
            entityId == "metadata" -> {
                val remoteHash = CanonicalHash.computeEntityContentHash(item.payload, item.deleted)
                if (item.deleted || item.payload !is JsonObject) {
                    tracked["metadata"] = SyncTrackedEntity("metadata", item.rev, remoteHash, item.deleted)
                    dirty["metadata"]?.let { dirty["metadata"] = it.copy(baseRev = item.rev) }
                    return
                }
                val merged = ConflictMerger.mergeMetadataRaw(local?.payload as? JsonObject, item.payload, preferRemote = true)
                val mergedHash = CanonicalHash.computeEntityContentHash(merged, false)
                store.saveMetadataRaw(merged, nowIso())
                localEntities["metadata"] = LocalEntity("metadata", "metadata", merged, mergedHash, nowIso())
                if (mergedHash == remoteHash) {
                    tracked["metadata"] = SyncTrackedEntity("metadata", item.rev, mergedHash, false)
                    dirty.remove("metadata")
                } else {
                    tracked["metadata"] = SyncTrackedEntity("metadata", item.rev, remoteHash, false)
                    dirty["metadata"] = DirtyMutation("metadata", "metadata", item.rev, false, merged, mergedHash, nowIso())
                }
            }
            entityId.startsWith("day:") -> {
                val parsed = parseDayEntityId(entityId) ?: return
                val (date, sectionId) = parsed
                val section = store.getSections().firstOrNull { it.id == sectionId }
                val localEntry = local?.payload?.let {
                    runCatching { TesseraJson.decodeFromJsonElement(DayEntryPayload.serializer(), it) }.getOrNull()
                }
                val remoteEntry = if (!item.deleted && item.payload is JsonObject) {
                    runCatching { TesseraJson.decodeFromJsonElement(DayEntryPayload.serializer(), item.payload) }.getOrNull()
                } else null

                val res = ConflictMerger.resolveDayEntryConflict(
                    date = date,
                    sectionId = sectionId,
                    section = section,
                    localEntry = localEntry,
                    remotePayload = remoteEntry,
                    remoteDeleted = item.deleted,
                    remoteUpdatedAt = item.clientUpdatedAt,
                    nowIso = nowIso
                )
                val winnerEl = res.payload?.let { TesseraJson.encodeToJsonElement(DayEntryPayload.serializer(), it) }
                val winnerHash = CanonicalHash.computeEntityContentHash(winnerEl, res.deleted)
                val remoteHash = CanonicalHash.computeEntityContentHash(item.payload, item.deleted)

                if (res.winnerIsRemote) {
                    val storedHash = applySingleToStore(entityId, res.deleted, winnerEl) ?: winnerHash
                    if (res.deleted || winnerEl == null) localEntities.remove(entityId)
                    else localEntities[entityId] = LocalEntity(entityId, "day_entry", winnerEl, storedHash, res.payload.updatedAt)
                    dirty.remove(entityId)
                    tracked[entityId] = SyncTrackedEntity(entityId, item.rev, storedHash, res.deleted)
                } else {
                    tracked[entityId] = SyncTrackedEntity(entityId, item.rev, remoteHash, item.deleted)
                    dirty[entityId] = DirtyMutation(entityId, "day_entry", item.rev, res.deleted, winnerEl, winnerHash, res.payload?.updatedAt ?: nowIso())
                }

                res.conflictNote?.let { note -> addConflictNote(note, localEntities, dirty, conflictNotes) }
            }
            entityId.startsWith("note:") -> {
                val noteId = parseNoteEntityId(entityId) ?: return
                val localNote = local?.payload?.let {
                    runCatching { TesseraJson.decodeFromJsonElement(NoteItem.serializer(), it) }.getOrNull()
                }
                val remoteNote = if (!item.deleted && item.payload is JsonObject) {
                    runCatching { TesseraJson.decodeFromJsonElement(NoteItem.serializer(), item.payload).copy(id = noteId) }.getOrNull()
                } else null

                val res = ConflictMerger.resolveNoteConflict(
                    localNote = localNote,
                    remoteNote = remoteNote,
                    remoteDeleted = item.deleted,
                    remoteUpdatedAt = item.clientUpdatedAt,
                    nowIso = nowIso
                )
                val winnerEl = res.payload?.let { TesseraJson.encodeToJsonElement(NoteItem.serializer(), it) }
                val winnerHash = CanonicalHash.computeEntityContentHash(winnerEl, res.deleted)
                val remoteHash = CanonicalHash.computeEntityContentHash(item.payload, item.deleted)

                if (res.winnerIsRemote) {
                    val storedHash = applySingleToStore(entityId, res.deleted, winnerEl) ?: winnerHash
                    if (res.deleted || winnerEl == null) localEntities.remove(entityId)
                    else localEntities[entityId] = LocalEntity(entityId, "note", winnerEl, storedHash, res.payload.updatedAt)
                    dirty.remove(entityId)
                    tracked[entityId] = SyncTrackedEntity(entityId, item.rev, storedHash, res.deleted)
                } else {
                    tracked[entityId] = SyncTrackedEntity(entityId, item.rev, remoteHash, item.deleted)
                    dirty[entityId] = DirtyMutation(entityId, "note", item.rev, res.deleted, winnerEl, winnerHash, res.payload?.updatedAt ?: nowIso())
                }

                res.conflictNote?.let { note -> addConflictNote(note, localEntities, dirty, conflictNotes) }
            }
        }
    }

    private fun addConflictNote(
        note: NoteItem,
        localEntities: MutableMap<String, LocalEntity>,
        dirty: MutableMap<String, DirtyMutation>,
        conflictNotes: MutableList<String>
    ) {
        val el = TesseraJson.encodeToJsonElement(NoteItem.serializer(), note)
        val hash = CanonicalHash.computeEntityContentHash(el, false)
        store.upsertNote(note)
        localEntities[note.entityId] = LocalEntity(note.entityId, "note", el, hash, note.updatedAt)
        dirty[note.entityId] = DirtyMutation(note.entityId, "note", 0L, false, el, hash, note.updatedAt)
        conflictNotes.add(note.displayTitle)
    }

    suspend fun syncNow(): SyncSummary = mutex.withLock {
        val startEpoch = epoch
        val account = store.getAccount()
        if (!account.isSignedIn) {
            return@withLock SyncSummary(ok = false, skipped = true, error = "尚未登录同步账号")
        }

        val scopeKey = scopeKeyFor(account)
        var lastPulledRev = store.getSyncCursor(scopeKey)
        var tracked = store.getTrackedEntities(scopeKey).toMutableMap()

        try {
            // Phase 1: Pull all remote pages first.
            val pulledById = linkedMapOf<String, RemoteSyncItem>()
            var resetRequired = false
            var since = lastPulledRev
            var nextCursor = lastPulledRev
            var hasMore = true
            var pages = 0

            while (hasMore && pages < 200) {
                if (epoch != startEpoch) return@withLock SyncSummary(ok = false, skipped = true, error = "同步已取消")
                pages += 1
                val res = api.pullChanges(account.serverUrl, account.token, since = since, limit = 500)
                if (res.resetRequired) {
                    // Server DB rolled back: discard any stale items from earlier pages.
                    resetRequired = true
                    pulledById.clear()
                    nextCursor = 0L
                }
                for (item in res.items) {
                    val prev = pulledById[item.entityId]
                    if (prev == null || item.rev >= prev.rev) {
                        pulledById[item.entityId] = item
                    }
                }
                since = res.cursorRev
                nextCursor = maxOf(nextCursor, res.cursorRev)
                hasMore = res.hasMore
            }

            if (epoch != startEpoch) return@withLock SyncSummary(ok = false, skipped = true, error = "同步已取消")

            // Reconcile against fresh local state; retry cleanly if a local edit happened during scan.
            var localEntities: MutableMap<String, LocalEntity> = linkedMapOf()
            var dirty: MutableMap<String, DirtyMutation> = linkedMapOf()
            val conflictNotes = mutableListOf<String>()
            var pulledCount = 0
            var pushedCount = 0

            val orderedItems = pulledById.values.sortedWith(
                compareBy<RemoteSyncItem> { if (it.entityId == "sections") 0 else 1 }.thenBy { it.rev }
            )

            for (raceAttempt in 0..MAX_WRITE_RACE_RETRIES) {
                if (epoch != startEpoch) return@withLock SyncSummary(ok = false, skipped = true, error = "同步已取消")
                val writeSeqBefore = store.getWriteSeq()
                tracked = if (resetRequired) linkedMapOf() else store.getTrackedEntities(scopeKey).toMutableMap()
                localEntities = scanLocalEntities()
                dirty = computeDirty(localEntities, tracked)
                if (store.getWriteSeq() != writeSeqBefore && raceAttempt < MAX_WRITE_RACE_RETRIES) {
                    continue
                }

                for (item in orderedItems) {
                    if (entityTypeOf(item.entityId) == null) continue
                    val normalizedHash = if (item.deleted || item.payload == null) "DELETED"
                    else CanonicalHash.computeEntityContentHash(item.payload, false)

                    val localDirty = dirty[item.entityId]
                    if (localDirty == null) {
                        val storedHash = applySingleToStore(item.entityId, item.deleted, item.payload) ?: continue
                        if (item.deleted || item.payload == null) {
                            localEntities.remove(item.entityId)
                        } else {
                            localEntities[item.entityId] = LocalEntity(
                                item.entityId, item.entityType, item.payload, storedHash, item.clientUpdatedAt
                            )
                        }
                        tracked[item.entityId] = SyncTrackedEntity(item.entityId, item.rev, storedHash, item.deleted)
                        pulledCount += 1
                    } else if (localDirty.deleted == item.deleted && localDirty.contentHash == normalizedHash) {
                        tracked[item.entityId] = SyncTrackedEntity(item.entityId, item.rev, localDirty.contentHash, item.deleted)
                        dirty.remove(item.entityId)
                    } else {
                        resolveConflict(item, localEntities, tracked, dirty, conflictNotes, refreshLocalFromStore = false)
                        pulledCount += 1
                    }
                }
                break
            }

            if (epoch != startEpoch) return@withLock SyncSummary(ok = false, skipped = true, error = "同步已取消")

            lastPulledRev = nextCursor
            if (resetRequired) store.replaceTrackedEntities(scopeKey, tracked) else store.saveTrackedEntities(scopeKey, tracked)
            store.saveSyncCursor(scopeKey, lastPulledRev)

            // Phase 2: Push dirty local mutations with bounded conflict retries.
            var attempt = 0
            while (dirty.isNotEmpty() && attempt <= MAX_CONFLICT_RETRIES) {
                if (epoch != startEpoch) return@withLock SyncSummary(ok = false, skipped = true, error = "同步已取消")
                attempt += 1
                var hadConflicts = false
                val pending = dirty.values.toList()

                var offset = 0
                while (offset < pending.size) {
                    if (epoch != startEpoch) return@withLock SyncSummary(ok = false, skipped = true, error = "同步已取消")
                    val batch = pending.subList(offset, minOf(offset + PUSH_BATCH_SIZE, pending.size))
                    offset += PUSH_BATCH_SIZE

                    val pushRes = api.pushMutations(
                        serverUrl = account.serverUrl,
                        token = account.token,
                        body = PushRequestBody(
                            deviceId = account.deviceId,
                            mutations = batch.map {
                                PushMutationDto(
                                    entityId = it.entityId,
                                    entityType = it.entityType,
                                    baseRev = it.baseRev,
                                    deleted = it.deleted,
                                    payload = it.payload,
                                    clientUpdatedAt = it.clientUpdatedAt
                                )
                            }
                        )
                    )
                    if (epoch != startEpoch) return@withLock SyncSummary(ok = false, skipped = true, error = "同步已取消")

                    var batchClean = true
                    val appliedRevs = mutableListOf<Long>()
                    for (result in pushRes.results) {
                        val original = dirty[result.entityId] ?: continue
                        if (result.status == "applied" && result.rev != null) {
                            tracked[result.entityId] = SyncTrackedEntity(
                                entityId = result.entityId,
                                baseRev = result.rev,
                                contentHash = original.contentHash,
                                deleted = original.deleted
                            )
                            dirty.remove(result.entityId)
                            pushedCount += 1
                            if (!result.idempotent) appliedRevs.add(result.rev)
                        } else if (result.status == "conflict" && result.serverItem != null) {
                            batchClean = false
                            hadConflicts = true
                            resolveConflict(
                                result.serverItem,
                                localEntities,
                                tracked,
                                dirty,
                                conflictNotes,
                                refreshLocalFromStore = true
                            )
                            pulledCount += 1
                        }
                    }

                    if (batchClean && appliedRevs.isNotEmpty()) {
                        val minRev = appliedRevs.min()
                        val maxRev = appliedRevs.max()
                        if (minRev == lastPulledRev + 1L && maxRev == pushRes.latestRev) {
                            lastPulledRev = pushRes.latestRev
                        }
                    }

                    store.saveTrackedEntities(scopeKey, tracked)
                    store.saveSyncCursor(scopeKey, lastPulledRev)
                }

                if (!hadConflicts) break
            }

            if (epoch != startEpoch) return@withLock SyncSummary(ok = false, skipped = true, error = "同步已取消")

            val finishedAt = nowIso()
            store.updateSyncOutcomeIfTokenMatches(account.token, lastSyncedAt = finishedAt, lastError = null)

            SyncSummary(
                ok = true,
                pulledCount = pulledCount,
                pushedCount = pushedCount,
                conflictNotes = conflictNotes
            )
        } catch (e: Exception) {
            val message = e.message ?: "同步失败"
            if (epoch == startEpoch) {
                store.updateSyncOutcomeIfTokenMatches(account.token, lastSyncedAt = null, lastError = message)
            }
            SyncSummary(ok = false, error = message)
        }
    }

    companion object {
        private const val PUSH_BATCH_SIZE = 100
        private const val MAX_CONFLICT_RETRIES = 2
        private const val MAX_WRITE_RACE_RETRIES = 2
        private const val FALLBACK_EPOCH = "1970-01-01T00:00:00.000Z"

        private val DAY_ID_REGEX = Regex("^day:(\\d{4}-\\d{2}-\\d{2}):([a-zA-Z0-9_-]{1,128})$")
        private val NOTE_ID_REGEX = Regex("^note:([a-zA-Z0-9_-]{1,128})$")
        private val WINDOWS_RESERVED_REGEX = Regex("^(con|prn|aux|nul|com[0-9]|lpt[0-9])$", RegexOption.IGNORE_CASE)

        fun isValidDayEntityId(id: String): Boolean = parseDayEntityId(id) != null
        fun isValidNoteEntityId(id: String): Boolean = parseNoteEntityId(id) != null

        fun parseDayEntityId(id: String): Pair<String, String>? {
            val match = DAY_ID_REGEX.matchEntire(id) ?: return null
            val dateStr = match.groupValues[1]
            val sectionId = match.groupValues[2]
            if (WINDOWS_RESERVED_REGEX.matches(sectionId)) return null
            val date = CountdownLogic.parseDate(dateStr) ?: return null
            if (date.year < 1900 || date.year > 2200) return null
            return dateStr to sectionId
        }

        fun parseNoteEntityId(id: String): String? {
            val match = NOTE_ID_REGEX.matchEntire(id) ?: return null
            val noteId = match.groupValues[1]
            if (noteId.equals("index", ignoreCase = true) || WINDOWS_RESERVED_REGEX.matches(noteId)) return null
            return noteId
        }

        fun entityTypeOf(id: String): String? = when {
            id == "sections" -> "sections"
            id == "metadata" -> "metadata"
            isValidDayEntityId(id) -> "day_entry"
            isValidNoteEntityId(id) -> "note"
            else -> null
        }
    }
}
