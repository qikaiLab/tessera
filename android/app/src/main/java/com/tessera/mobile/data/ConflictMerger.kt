package com.tessera.mobile.data

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import java.time.Instant
import java.util.UUID

/**
 * Lossless conflict resolution matching Windows `src/main/sync/conflictMerge.js`:
 * - Raw JsonArray/JsonObject merging for `sections` and `metadata` preserves unknown/optional
 *   desktop keys byte-for-byte without injecting nulls.
 * - Number day entries: LWW by updatedAt.
 * - Text day entries & Notes: newer (or non-deleted) version stays active; losing non-empty
 *   content is preserved as a separate "同步冲突副本" note that syncs back to both devices.
 */
object ConflictMerger {

    data class DayConflictResult(
        val winnerIsRemote: Boolean,
        val deleted: Boolean,
        val payload: DayEntryPayload?,
        val conflictNote: NoteItem?
    )

    data class NoteConflictResult(
        val winnerIsRemote: Boolean,
        val deleted: Boolean,
        val payload: NoteItem?,
        val conflictNote: NoteItem?
    )

    private fun parseTs(iso: String?): Long {
        if (iso.isNullOrBlank()) return 0L
        return runCatching { Instant.parse(iso).toEpochMilli() }.getOrDefault(0L)
    }

    private fun unquotedIdKey(obj: JsonObject): String? {
        val idEl = obj["id"] ?: return null
        val prim = idEl as? JsonPrimitive ?: return null
        return prim.contentOrNull?.takeIf { it.isNotBlank() && it != "null" }
    }

    fun mergeSectionsRaw(local: JsonArray?, remote: JsonArray?, preferRemote: Boolean = true): JsonArray {
        val first = if (preferRemote) remote.orEmpty() else local.orEmpty()
        val second = if (preferRemote) local.orEmpty() else remote.orEmpty()
        val seen = linkedMapOf<String, JsonObject>()
        for (el in first + second) {
            val obj = el as? JsonObject ?: continue
            val id = unquotedIdKey(obj) ?: continue
            if (!seen.containsKey(id)) seen[id] = obj
        }
        val merged = seen.values.mapIndexed { idx, obj ->
            val map = obj.toMutableMap()
            map["order"] = JsonPrimitive(idx)
            JsonObject(map)
        }
        return JsonArray(merged)
    }

    fun mergeMetadataRaw(local: JsonObject?, remote: JsonObject?, preferRemote: Boolean = true): JsonObject {
        fun mergeByIdArray(key: String): JsonArray {
            val a = (local?.get(key) as? JsonArray).orEmpty()
            val b = (remote?.get(key) as? JsonArray).orEmpty()
            val ordered = if (preferRemote) b + a else a + b
            val map = linkedMapOf<String, JsonElement>()
            for (el in ordered) {
                val obj = el as? JsonObject
                val idKey = obj?.let(::unquotedIdKey) ?: CanonicalHash.canonicalString(el)
                if (!map.containsKey(idKey)) map[idKey] = el
            }
            return JsonArray(map.values.toList())
        }

        val favA = (local?.get("favorites") as? JsonArray).orEmpty()
        val favB = (remote?.get("favorites") as? JsonArray).orEmpty()
        val favOrdered = if (preferRemote) favB + favA else favA + favB
        val favMap = linkedMapOf<String, JsonElement>()
        for (el in favOrdered) {
            val obj = el as? JsonObject ?: continue
            val date = (obj["date"] as? JsonPrimitive)?.contentOrNull ?: continue
            val sectionId = (obj["sectionId"] as? JsonPrimitive)?.contentOrNull ?: continue
            val key = "$date::$sectionId"
            if (!favMap.containsKey(key)) favMap[key] = obj
        }

        return JsonObject(
            mapOf(
                "countdowns" to mergeByIdArray("countdowns"),
                "analytics" to mergeByIdArray("analytics"),
                "favorites" to JsonArray(favMap.values.toList())
            )
        )
    }

    fun resolveDayEntryConflict(
        date: String,
        sectionId: String,
        section: SectionItem?,
        localEntry: DayEntryPayload?,
        remotePayload: DayEntryPayload?,
        remoteDeleted: Boolean,
        remoteUpdatedAt: String?,
        nowIso: () -> String = { Instant.now().toString() }
    ): DayConflictResult {
        val localDeleted = localEntry == null
        val remoteIsDeleted = remoteDeleted || remotePayload == null
        val isNumber = section?.type == "number"

        if (localDeleted && remoteIsDeleted) return DayConflictResult(true, true, null, null)
        if (localDeleted) return DayConflictResult(true, false, remotePayload, null)
        if (remoteIsDeleted) return DayConflictResult(false, false, localEntry, null)

        val localMs = parseTs(localEntry.updatedAt)
        val remoteMs = parseTs(remotePayload.updatedAt.ifBlank { remoteUpdatedAt })
        val remoteWins = remoteMs > localMs

        if (isNumber) {
            return if (remoteWins) DayConflictResult(true, false, remotePayload, null)
            else DayConflictResult(false, false, localEntry, null)
        }

        val winnerPayload = if (remoteWins) remotePayload else localEntry
        val loserPayload = if (remoteWins) localEntry else remotePayload
        val sectionLabel = section?.name?.ifBlank { sectionId } ?: sectionId
        val ts = nowIso()
        val conflictNote = NoteItem(
            id = UUID.randomUUID().toString(),
            title = "同步冲突副本 · $date $sectionLabel",
            content = TiptapDocument.parseToDoc(loserPayload.value),
            createdAt = ts,
            updatedAt = ts,
            pinned = false,
            archived = false,
            fontSize = 14,
            dateLink = DateLink(type = "single", start = date, end = date)
        )

        return DayConflictResult(
            winnerIsRemote = remoteWins,
            deleted = false,
            payload = winnerPayload,
            conflictNote = conflictNote
        )
    }

    fun resolveNoteConflict(
        localNote: NoteItem?,
        remoteNote: NoteItem?,
        remoteDeleted: Boolean,
        remoteUpdatedAt: String?,
        nowIso: () -> String = { Instant.now().toString() }
    ): NoteConflictResult {
        val localDeleted = localNote == null
        val remoteIsDeleted = remoteDeleted || remoteNote == null

        if (localDeleted && remoteIsDeleted) return NoteConflictResult(true, true, null, null)
        if (localDeleted) return NoteConflictResult(true, false, remoteNote, null)
        if (remoteIsDeleted) return NoteConflictResult(false, false, localNote, null)

        val localMs = parseTs(localNote.updatedAt)
        val remoteMs = parseTs(remoteNote.updatedAt.ifBlank { remoteUpdatedAt })
        val remoteWins = remoteMs > localMs
        val winner = if (remoteWins) remoteNote else localNote
        val loser = if (remoteWins) localNote else remoteNote

        val ts = nowIso()
        val conflictNote = NoteItem(
            id = UUID.randomUUID().toString(),
            title = "${loser.displayTitle}（同步冲突副本）",
            content = loser.content,
            createdAt = ts,
            updatedAt = ts,
            pinned = false,
            archived = false,
            fontSize = loser.fontSize.coerceIn(12, 24),
            dateLink = loser.dateLink
        )

        return NoteConflictResult(
            winnerIsRemote = remoteWins,
            deleted = false,
            payload = winner,
            conflictNote = conflictNote
        )
    }
}
