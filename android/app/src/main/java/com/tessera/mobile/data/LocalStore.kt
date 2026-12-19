package com.tessera.mobile.data

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.os.Build
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import java.time.Instant
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong

interface TesseraLocalStore {
    fun getSections(): List<SectionItem>
    fun getRawSectionsElement(): JsonArray?
    fun hasStoredSections(): Boolean
    fun saveSectionsRaw(element: JsonArray, updatedAt: String = Instant.now().toString())
    fun saveSections(sections: List<SectionItem>, updatedAt: String = Instant.now().toString())

    fun getMetadata(): MetadataPayload
    fun getRawMetadataElement(): JsonObject?
    fun hasStoredMetadata(): Boolean
    fun saveMetadataRaw(element: JsonObject, updatedAt: String = Instant.now().toString())
    fun saveMetadataFavorites(favorites: List<FavoriteItem>, updatedAt: String = Instant.now().toString())

    fun getDayEntries(date: String): Map<String, DayEntryRecord>
    fun getDayEntry(date: String, sectionId: String): DayEntryRecord?
    fun getAllDayEntries(): List<DayEntryRecord>
    fun getDatesWithData(): Set<String>
    fun upsertDayEntry(date: String, sectionId: String, value: String, updatedAt: String = Instant.now().toString())
    fun deleteDayEntry(date: String, sectionId: String)

    fun getNotes(): List<NoteItem>
    fun getNote(id: String): NoteItem?
    fun upsertNote(note: NoteItem)
    fun deleteNote(id: String)

    fun getSyncCursor(scopeKey: String): Long
    fun saveSyncCursor(scopeKey: String, rev: Long)
    fun getTrackedEntities(scopeKey: String): Map<String, SyncTrackedEntity>
    fun saveTrackedEntities(scopeKey: String, entities: Map<String, SyncTrackedEntity>)
    fun replaceTrackedEntities(scopeKey: String, entities: Map<String, SyncTrackedEntity>)

    fun getAccount(): SyncAccount
    fun saveAccount(account: SyncAccount)
    fun updateSyncOutcomeIfTokenMatches(expectedToken: String, lastSyncedAt: String?, lastError: String?)
    fun clearSession(): SyncAccount
    fun getThemeMode(): ThemeMode
    fun saveThemeMode(mode: ThemeMode)

    fun getWriteSeq(): Long
    fun incrementWriteSeq(): Long
}

class SQLiteLocalStore(context: Context) : SQLiteOpenHelper(context.applicationContext, DB_NAME, null, DB_VERSION), TesseraLocalStore {

    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val accountLock = Any()
    private val writeSeq = AtomicLong(0L)

    override fun onConfigure(db: SQLiteDatabase) {
        super.onConfigure(db)
        db.enableWriteAheadLogging()
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS kv_entities (
                entity_id TEXT PRIMARY KEY,
                payload_json TEXT NOT NULL,
                updated_at TEXT NOT NULL
            )
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS day_entries (
                date TEXT NOT NULL,
                section_id TEXT NOT NULL,
                value TEXT NOT NULL,
                updated_at TEXT NOT NULL,
                PRIMARY KEY (date, section_id)
            )
            """.trimIndent()
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_day_entries_date ON day_entries(date)")
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS notes (
                id TEXT PRIMARY KEY,
                payload_json TEXT NOT NULL,
                updated_at TEXT NOT NULL,
                pinned INTEGER NOT NULL DEFAULT 0,
                archived INTEGER NOT NULL DEFAULT 0
            )
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS sync_cursors (
                scope_key TEXT PRIMARY KEY,
                last_pulled_rev INTEGER NOT NULL DEFAULT 0
            )
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS sync_tracked (
                scope_key TEXT NOT NULL,
                entity_id TEXT NOT NULL,
                base_rev INTEGER NOT NULL,
                content_hash TEXT NOT NULL,
                deleted INTEGER NOT NULL DEFAULT 0,
                PRIMARY KEY (scope_key, entity_id)
            )
            """.trimIndent()
        )
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit

    override fun getWriteSeq(): Long = writeSeq.get()

    override fun incrementWriteSeq(): Long = writeSeq.incrementAndGet()

    override fun hasStoredSections(): Boolean {
        return readableDatabase.rawQuery("SELECT 1 FROM kv_entities WHERE entity_id = 'sections' LIMIT 1", null).use {
            it.moveToFirst()
        }
    }

    override fun getRawSectionsElement(): JsonArray? {
        val raw = readableDatabase.rawQuery("SELECT payload_json FROM kv_entities WHERE entity_id = 'sections'", null).use {
            if (it.moveToFirst()) it.getString(0) else null
        } ?: return null
        return runCatching { TesseraJson.parseToJsonElement(raw) as? JsonArray }.getOrNull()
    }

    override fun getSections(): List<SectionItem> {
        val raw = getRawSectionsElement() ?: return DefaultSections.list()
        return runCatching {
            TesseraJson.decodeFromJsonElement(ListSerializer(SectionItem.serializer()), raw)
        }.getOrElse { DefaultSections.list() }.sortedBy { it.order }
    }

    override fun saveSectionsRaw(element: JsonArray, updatedAt: String) {
        val json = TesseraJson.encodeToString(JsonArray.serializer(), element)
        val values = ContentValues().apply {
            put("entity_id", "sections")
            put("payload_json", json)
            put("updated_at", updatedAt)
        }
        writableDatabase.insertWithOnConflict("kv_entities", null, values, SQLiteDatabase.CONFLICT_REPLACE)
    }

    override fun saveSections(sections: List<SectionItem>, updatedAt: String) {
        val arr = TesseraJson.encodeToJsonElement(ListSerializer(SectionItem.serializer()), sections) as JsonArray
        saveSectionsRaw(arr, updatedAt)
    }

    override fun hasStoredMetadata(): Boolean {
        return readableDatabase.rawQuery("SELECT 1 FROM kv_entities WHERE entity_id = 'metadata' LIMIT 1", null).use {
            it.moveToFirst()
        }
    }

    override fun getRawMetadataElement(): JsonObject? {
        val raw = readableDatabase.rawQuery("SELECT payload_json FROM kv_entities WHERE entity_id = 'metadata'", null).use {
            if (it.moveToFirst()) it.getString(0) else null
        } ?: return null
        return runCatching { TesseraJson.parseToJsonElement(raw) as? JsonObject }.getOrNull()
    }

    override fun getMetadata(): MetadataPayload {
        val raw = getRawMetadataElement() ?: return MetadataPayload()
        return runCatching {
            TesseraJson.decodeFromJsonElement(MetadataPayload.serializer(), raw)
        }.getOrElse { MetadataPayload() }
    }

    override fun saveMetadataRaw(element: JsonObject, updatedAt: String) {
        val json = TesseraJson.encodeToString(JsonObject.serializer(), element)
        val values = ContentValues().apply {
            put("entity_id", "metadata")
            put("payload_json", json)
            put("updated_at", updatedAt)
        }
        writableDatabase.insertWithOnConflict("kv_entities", null, values, SQLiteDatabase.CONFLICT_REPLACE)
    }

    // Patches ONLY `favorites` inside the stored metadata JsonObject so desktop `countdowns` and
    // `analytics` JSON (including optional fields) remain byte-for-byte untouched.
    override fun saveMetadataFavorites(favorites: List<FavoriteItem>, updatedAt: String) {
        val existing = getRawMetadataElement()
        val map = linkedMapOf<String, JsonElement>()
        if (existing != null) {
            map.putAll(existing)
        } else {
            map["countdowns"] = JsonArray(emptyList())
            map["analytics"] = JsonArray(emptyList())
        }
        map["favorites"] = TesseraJson.encodeToJsonElement(ListSerializer(FavoriteItem.serializer()), favorites)
        saveMetadataRaw(JsonObject(map), updatedAt)
    }

    override fun getDayEntries(date: String): Map<String, DayEntryRecord> {
        val result = linkedMapOf<String, DayEntryRecord>()
        readableDatabase.rawQuery(
            "SELECT section_id, value, updated_at FROM day_entries WHERE date = ?",
            arrayOf(date)
        ).use { cursor ->
            while (cursor.moveToNext()) {
                val sectionId = cursor.getString(0)
                val value = cursor.getString(1)
                val updatedAt = cursor.getString(2)
                result[sectionId] = DayEntryRecord(date, sectionId, value, updatedAt)
            }
        }
        return result
    }

    override fun getDayEntry(date: String, sectionId: String): DayEntryRecord? {
        readableDatabase.rawQuery(
            "SELECT value, updated_at FROM day_entries WHERE date = ? AND section_id = ?",
            arrayOf(date, sectionId)
        ).use { cursor ->
            if (cursor.moveToFirst()) {
                return DayEntryRecord(date, sectionId, cursor.getString(0), cursor.getString(1))
            }
        }
        return null
    }

    override fun getAllDayEntries(): List<DayEntryRecord> {
        val result = mutableListOf<DayEntryRecord>()
        readableDatabase.rawQuery(
            "SELECT date, section_id, value, updated_at FROM day_entries ORDER BY date DESC",
            null
        ).use { cursor ->
            while (cursor.moveToNext()) {
                result.add(
                    DayEntryRecord(
                        date = cursor.getString(0),
                        sectionId = cursor.getString(1),
                        value = cursor.getString(2),
                        updatedAt = cursor.getString(3)
                    )
                )
            }
        }
        return result
    }

    override fun getDatesWithData(): Set<String> {
        val result = linkedSetOf<String>()
        readableDatabase.rawQuery("SELECT DISTINCT date FROM day_entries ORDER BY date DESC", null).use { cursor ->
            while (cursor.moveToNext()) {
                result.add(cursor.getString(0))
            }
        }
        return result
    }

    override fun upsertDayEntry(date: String, sectionId: String, value: String, updatedAt: String) {
        if (TiptapDocument.isEntryValueEmpty(value)) {
            deleteDayEntry(date, sectionId)
            return
        }
        val values = ContentValues().apply {
            put("date", date)
            put("section_id", sectionId)
            put("value", value)
            put("updated_at", updatedAt)
        }
        writableDatabase.insertWithOnConflict("day_entries", null, values, SQLiteDatabase.CONFLICT_REPLACE)
    }

    override fun deleteDayEntry(date: String, sectionId: String) {
        writableDatabase.delete("day_entries", "date = ? AND section_id = ?", arrayOf(date, sectionId))
    }

    override fun getNotes(): List<NoteItem> {
        val list = mutableListOf<NoteItem>()
        readableDatabase.rawQuery("SELECT payload_json FROM notes ORDER BY pinned DESC, updated_at DESC", null).use { cursor ->
            while (cursor.moveToNext()) {
                val raw = cursor.getString(0)
                runCatching { TesseraJson.decodeFromString(NoteItem.serializer(), raw) }.getOrNull()?.let { list.add(it) }
            }
        }
        return list
    }

    override fun getNote(id: String): NoteItem? {
        val raw = readableDatabase.rawQuery("SELECT payload_json FROM notes WHERE id = ?", arrayOf(id)).use {
            if (it.moveToFirst()) it.getString(0) else null
        } ?: return null
        return runCatching { TesseraJson.decodeFromString(NoteItem.serializer(), raw) }.getOrNull()
    }

    override fun upsertNote(note: NoteItem) {
        val json = TesseraJson.encodeToString(NoteItem.serializer(), note)
        val values = ContentValues().apply {
            put("id", note.id)
            put("payload_json", json)
            put("updated_at", note.updatedAt)
            put("pinned", if (note.pinned) 1 else 0)
            put("archived", if (note.archived) 1 else 0)
        }
        writableDatabase.insertWithOnConflict("notes", null, values, SQLiteDatabase.CONFLICT_REPLACE)
    }

    override fun deleteNote(id: String) {
        writableDatabase.delete("notes", "id = ?", arrayOf(id))
    }

    override fun getSyncCursor(scopeKey: String): Long {
        return readableDatabase.rawQuery("SELECT last_pulled_rev FROM sync_cursors WHERE scope_key = ?", arrayOf(scopeKey)).use {
            if (it.moveToFirst()) it.getLong(0) else 0L
        }
    }

    override fun saveSyncCursor(scopeKey: String, rev: Long) {
        val values = ContentValues().apply {
            put("scope_key", scopeKey)
            put("last_pulled_rev", rev.coerceAtLeast(0L))
        }
        writableDatabase.insertWithOnConflict("sync_cursors", null, values, SQLiteDatabase.CONFLICT_REPLACE)
    }

    override fun getTrackedEntities(scopeKey: String): Map<String, SyncTrackedEntity> {
        val map = linkedMapOf<String, SyncTrackedEntity>()
        readableDatabase.rawQuery(
            "SELECT entity_id, base_rev, content_hash, deleted FROM sync_tracked WHERE scope_key = ?",
            arrayOf(scopeKey)
        ).use { cursor ->
            while (cursor.moveToNext()) {
                val entityId = cursor.getString(0)
                map[entityId] = SyncTrackedEntity(
                    entityId = entityId,
                    baseRev = cursor.getLong(1),
                    contentHash = cursor.getString(2),
                    deleted = cursor.getInt(3) != 0
                )
            }
        }
        return map
    }

    override fun saveTrackedEntities(scopeKey: String, entities: Map<String, SyncTrackedEntity>) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            for (entity in entities.values) {
                val values = ContentValues().apply {
                    put("scope_key", scopeKey)
                    put("entity_id", entity.entityId)
                    put("base_rev", entity.baseRev)
                    put("content_hash", entity.contentHash)
                    put("deleted", if (entity.deleted) 1 else 0)
                }
                db.insertWithOnConflict("sync_tracked", null, values, SQLiteDatabase.CONFLICT_REPLACE)
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    override fun replaceTrackedEntities(scopeKey: String, entities: Map<String, SyncTrackedEntity>) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            db.delete("sync_tracked", "scope_key = ?", arrayOf(scopeKey))
            for (entity in entities.values) {
                val values = ContentValues().apply {
                    put("scope_key", scopeKey)
                    put("entity_id", entity.entityId)
                    put("base_rev", entity.baseRev)
                    put("content_hash", entity.contentHash)
                    put("deleted", if (entity.deleted) 1 else 0)
                }
                db.insertWithOnConflict("sync_tracked", null, values, SQLiteDatabase.CONFLICT_REPLACE)
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    private fun ensureDeviceIdLocked(): String {
        val existing = prefs.getString("device_id", null)
        if (!existing.isNullOrBlank()) return existing
        val created = "and-${UUID.randomUUID()}"
        prefs.edit().putString("device_id", created).commit()
        return created
    }

    override fun getAccount(): SyncAccount = synchronized(accountLock) {
        val deviceId = ensureDeviceIdLocked()
        val defaultName = "${Build.MANUFACTURER.orEmpty()} ${Build.MODEL.orEmpty()}".trim().ifEmpty { "Android (Tessera)" }
        SyncAccount(
            deviceId = deviceId,
            deviceName = prefs.getString("device_name", null) ?: defaultName,
            serverUrl = prefs.getString("server_url", "") ?: "",
            username = prefs.getString("username", "") ?: "",
            userId = if (prefs.contains("user_id")) prefs.getLong("user_id", 0L) else null,
            token = prefs.getString("token", "") ?: "",
            autoSync = prefs.getBoolean("auto_sync", true),
            lastSyncedAt = prefs.getString("last_synced_at", null),
            lastError = prefs.getString("last_error", null)
        )
    }

    override fun saveAccount(account: SyncAccount) = synchronized(accountLock) {
        val editor = prefs.edit()
            .putString("device_id", account.deviceId)
            .putString("device_name", account.deviceName)
            .putString("server_url", account.serverUrl)
            .putString("username", account.username)
            .putString("token", account.token)
            .putBoolean("auto_sync", account.autoSync)
        if (account.userId != null) editor.putLong("user_id", account.userId) else editor.remove("user_id")
        if (account.lastSyncedAt != null) editor.putString("last_synced_at", account.lastSyncedAt) else editor.remove("last_synced_at")
        if (account.lastError != null) editor.putString("last_error", account.lastError) else editor.remove("last_error")
        editor.commit()
        Unit
    }

    // Atomic conditional update so a finishing sync NEVER resurrects a token that logout() cleared.
    override fun updateSyncOutcomeIfTokenMatches(expectedToken: String, lastSyncedAt: String?, lastError: String?) = synchronized(accountLock) {
        val currentToken = prefs.getString("token", "") ?: ""
        if (currentToken != expectedToken || expectedToken.isBlank()) return
        val editor = prefs.edit()
        if (lastSyncedAt != null) editor.putString("last_synced_at", lastSyncedAt)
        if (lastError != null) editor.putString("last_error", lastError) else editor.remove("last_error")
        editor.commit()
        Unit
    }

    override fun clearSession(): SyncAccount = synchronized(accountLock) {
        val current = getAccount()
        val cleared = current.copy(
            username = "",
            userId = null,
            token = "",
            lastError = null
        )
        saveAccount(cleared)
        cleared
    }

    override fun getThemeMode(): ThemeMode = ThemeMode.fromKey(prefs.getString("theme_mode", ThemeMode.SYSTEM.key))

    override fun saveThemeMode(mode: ThemeMode) {
        prefs.edit().putString("theme_mode", mode.key).apply()
    }

    companion object {
        private const val DB_NAME = "tessera_mobile.db"
        private const val DB_VERSION = 1
        private const val PREFS_NAME = "tessera_sync_prefs"
    }
}
