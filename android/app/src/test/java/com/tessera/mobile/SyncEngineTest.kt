package com.tessera.mobile

import com.tessera.mobile.data.DayEntryRecord
import com.tessera.mobile.data.DefaultSections
import com.tessera.mobile.data.FavoriteItem
import com.tessera.mobile.data.MetadataPayload
import com.tessera.mobile.data.NoteItem
import com.tessera.mobile.data.SectionItem
import com.tessera.mobile.data.SyncAccount
import com.tessera.mobile.data.SyncApiClient
import com.tessera.mobile.data.SyncEngine
import com.tessera.mobile.data.SyncTrackedEntity
import com.tessera.mobile.data.TesseraJson
import com.tessera.mobile.data.TesseraLocalStore
import com.tessera.mobile.data.ThemeMode
import com.tessera.mobile.data.TiptapDocument
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

private class InMemoryLocalStore : TesseraLocalStore {
    private var rawSections: JsonArray? = null
    private var rawMetadata: JsonObject? = null
    private val days = linkedMapOf<Pair<String, String>, DayEntryRecord>()
    private val notes = linkedMapOf<String, NoteItem>()
    private val cursors = linkedMapOf<String, Long>()
    private val tracked = linkedMapOf<String, MutableMap<String, SyncTrackedEntity>>()
    private var account = SyncAccount(deviceId = "and-test-1", deviceName = "UnitTest")
    private var themeMode = ThemeMode.SYSTEM
    private var writeSeq = 0L

    override fun getSections(): List<SectionItem> = rawSections?.let {
        TesseraJson.decodeFromJsonElement(ListSerializer(SectionItem.serializer()), it).sortedBy { s -> s.order }
    } ?: DefaultSections.list()

    override fun getRawSectionsElement(): JsonArray? = rawSections
    override fun hasStoredSections(): Boolean = rawSections != null
    override fun saveSectionsRaw(element: JsonArray, updatedAt: String) { rawSections = element }
    override fun saveSections(sections: List<SectionItem>, updatedAt: String) {
        rawSections = TesseraJson.encodeToJsonElement(ListSerializer(SectionItem.serializer()), sections) as JsonArray
    }

    override fun getMetadata(): MetadataPayload = rawMetadata?.let {
        TesseraJson.decodeFromJsonElement(MetadataPayload.serializer(), it)
    } ?: MetadataPayload()

    override fun getRawMetadataElement(): JsonObject? = rawMetadata
    override fun hasStoredMetadata(): Boolean = rawMetadata != null
    override fun saveMetadataRaw(element: JsonObject, updatedAt: String) { rawMetadata = element }
    override fun saveMetadataFavorites(favorites: List<FavoriteItem>, updatedAt: String) {
        val map = linkedMapOf<String, JsonElement>()
        rawMetadata?.let { map.putAll(it) }
        map["favorites"] = TesseraJson.encodeToJsonElement(ListSerializer(FavoriteItem.serializer()), favorites)
        rawMetadata = JsonObject(map)
    }

    override fun getDayEntries(date: String): Map<String, DayEntryRecord> =
        days.filterKeys { it.first == date }.mapKeys { it.key.second }

    override fun getDayEntry(date: String, sectionId: String): DayEntryRecord? = days[date to sectionId]
    override fun getAllDayEntries(): List<DayEntryRecord> = days.values.toList()
    override fun getDatesWithData(): Set<String> = days.keys.map { it.first }.toSet()
    override fun upsertDayEntry(date: String, sectionId: String, value: String, updatedAt: String) {
        days[date to sectionId] = DayEntryRecord(date, sectionId, value, updatedAt)
    }
    override fun deleteDayEntry(date: String, sectionId: String) { days.remove(date to sectionId) }

    override fun getNotes(): List<NoteItem> = notes.values.toList()
    override fun getNote(id: String): NoteItem? = notes[id]
    override fun upsertNote(note: NoteItem) { notes[note.id] = note }
    override fun deleteNote(id: String) { notes.remove(id) }

    override fun getSyncCursor(scopeKey: String): Long = cursors[scopeKey] ?: 0L
    override fun saveSyncCursor(scopeKey: String, rev: Long) { cursors[scopeKey] = rev }
    override fun getTrackedEntities(scopeKey: String): Map<String, SyncTrackedEntity> =
        tracked[scopeKey]?.toMap() ?: emptyMap()
    override fun saveTrackedEntities(scopeKey: String, entities: Map<String, SyncTrackedEntity>) {
        tracked.getOrPut(scopeKey) { linkedMapOf() }.putAll(entities)
    }
    override fun replaceTrackedEntities(scopeKey: String, entities: Map<String, SyncTrackedEntity>) {
        tracked[scopeKey] = entities.toMutableMap()
    }

    override fun getAccount(): SyncAccount = account
    override fun saveAccount(account: SyncAccount) { this.account = account }
    override fun updateSyncOutcomeIfTokenMatches(expectedToken: String, lastSyncedAt: String?, lastError: String?) {
        if (account.token == expectedToken && expectedToken.isNotBlank()) {
            account = account.copy(lastSyncedAt = lastSyncedAt ?: account.lastSyncedAt, lastError = lastError)
        }
    }
    override fun clearSession(): SyncAccount {
        account = account.copy(username = "", userId = null, token = "", lastError = null)
        return account
    }
    override fun getThemeMode(): ThemeMode = themeMode
    override fun saveThemeMode(mode: ThemeMode) { themeMode = mode }
    override fun getWriteSeq(): Long = writeSeq
    override fun incrementWriteSeq(): Long { writeSeq += 1; return writeSeq }
}

class SyncEngineTest {

    private lateinit var server: MockWebServer

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun pullsDesktopEntryAndPreservesConflictCopyOnConcurrentTextEdit() = runTest {
        val store = InMemoryLocalStore()
        val baseUrl = server.url("").toString().trimEnd('/')
        store.saveAccount(
            SyncAccount(
                deviceId = "and-test-1",
                deviceName = "Pixel",
                serverUrl = baseUrl,
                username = "alice",
                userId = 1L,
                token = "ts_test_token"
            )
        )
        val localDoc = TiptapDocument.plainTextToSerializedDoc("手机端写的日记")
        store.upsertDayEntry("2026-12-19", "diary", localDoc, "2026-12-19T10:00:00Z")

        val remoteDocEscaped = TiptapDocument.plainTextToSerializedDoc("电脑端写的更新日记")
            .replace("\\", "\\\\")
            .replace("\"", "\\\"")

        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """
                {
                  "ok": true,
                  "items": [
                    {
                      "entityId": "day:2026-12-19:diary",
                      "entityType": "day_entry",
                      "payload": { "value": "$remoteDocEscaped", "updatedAt": "2026-12-19T10:05:00Z" },
                      "deleted": false,
                      "contentHash": "remote-hash-1",
                      "clientUpdatedAt": "2026-12-19T10:05:00Z",
                      "rev": 5,
                      "updatedByDevice": "win-1"
                    }
                  ],
                  "hasMore": false,
                  "cursorRev": 5,
                  "latestRev": 5,
                  "resetRequired": false,
                  "serverTime": "2026-12-19T10:06:00Z"
                }
                """.trimIndent()
            )
        )

        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """
                {
                  "ok": true,
                  "results": [],
                  "latestRev": 6,
                  "serverTime": "2026-12-19T10:06:01Z"
                }
                """.trimIndent()
            )
        )

        val engine = SyncEngine(store, SyncApiClient())
        val summary = engine.syncNow()

        assertTrue("Sync should succeed: ${summary.error}", summary.ok)
        assertEquals(1, summary.conflictNotes.size)
        assertTrue(summary.conflictNotes[0].contains("同步冲突副本"))

        val activeText = TiptapDocument.extractPlainTextFromValue(store.getDayEntries("2026-12-19")["diary"]?.value)
        assertEquals("电脑端写的更新日记", activeText)

        val notes = store.getNotes()
        assertEquals(1, notes.size)
        assertTrue(notes[0].title.contains("同步冲突副本"))
        assertEquals("手机端写的日记", TiptapDocument.extractPlainText(notes[0].content))
    }

    @Test
    fun pullingDesktopSectionsWithoutOptionalKeysCausesZeroRePushOnNextSync() = runTest {
        val store = InMemoryLocalStore()
        val baseUrl = server.url("").toString().trimEnd('/')
        store.saveAccount(
            SyncAccount(
                deviceId = "and-test-1",
                deviceName = "Pixel",
                serverUrl = baseUrl,
                username = "alice",
                userId = 1L,
                token = "ts_test_token"
            )
        )

        // Desktop sections omit optional `color` and `numberDefaultMode` keys.
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """
                {
                  "ok": true,
                  "items": [
                    {
                      "entityId": "sections",
                      "entityType": "sections",
                      "payload": [
                        { "id": "diary", "name": "日记", "type": "text", "unit": "", "resident": true, "order": 0 }
                      ],
                      "deleted": false,
                      "contentHash": "irrelevant",
                      "clientUpdatedAt": "2026-12-19T10:00:00Z",
                      "rev": 1,
                      "updatedByDevice": "win-1"
                    }
                  ],
                  "hasMore": false,
                  "cursorRev": 1,
                  "latestRev": 1,
                  "resetRequired": false,
                  "serverTime": "2026-12-19T10:00:01Z"
                }
                """.trimIndent()
            )
        )

        val engine = SyncEngine(store, SyncApiClient())
        val first = engine.syncNow()
        assertTrue(first.ok)
        assertEquals(1, first.pulledCount)
        assertEquals(0, first.pushedCount)

        // Second sync returns no remote changes — Android MUST NOT falsely push `sections` back!
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """
                {
                  "ok": true,
                  "items": [],
                  "hasMore": false,
                  "cursorRev": 1,
                  "latestRev": 1,
                  "resetRequired": false,
                  "serverTime": "2026-12-19T10:01:00Z"
                }
                """.trimIndent()
            )
        )

        val second = engine.syncNow()
        assertTrue(second.ok)
        assertEquals(0, second.pulledCount)
        assertEquals(0, second.pushedCount)
        assertEquals(2, server.requestCount)
    }

    @Test
    fun liveCrossPlatformSyncRoundTripWhenEnvConfigured() = runTest {
        val liveUrl = System.getenv("TESSERA_LIVE_SYNC_URL") ?: return@runTest
        val username = System.getenv("TESSERA_LIVE_SYNC_USER") ?: return@runTest
        val password = System.getenv("TESSERA_LIVE_SYNC_PASS") ?: return@runTest

        val store = InMemoryLocalStore()
        val api = SyncApiClient()
        val loginRes = api.login(
            liveUrl,
            com.tessera.mobile.data.LoginRequestBody(
                username = username,
                password = password,
                deviceId = "and-cross-e2e",
                deviceName = "AndroidE2E",
                platform = "android"
            )
        )
        store.saveAccount(
            SyncAccount(
                deviceId = "and-cross-e2e",
                deviceName = "AndroidE2E",
                serverUrl = liveUrl,
                username = username,
                userId = loginRes.user!!.id,
                token = loginRes.token
            )
        )

        val engine = SyncEngine(store, api)
        // 1. Initial pull from Windows via live sync-server
        val pull1 = engine.syncNow()
        assertTrue("Initial pull failed: ${pull1.error}", pull1.ok)
        assertTrue("Expected pulled entities >= 3, got ${pull1.pulledCount}", pull1.pulledCount >= 3)
        assertEquals(0, pull1.pushedCount)

        // 2. Immediate second sync MUST be a complete no-op (proves byte-for-byte hash parity!)
        val pull2 = engine.syncNow()
        assertTrue(pull2.ok)
        assertEquals(0, pull2.pulledCount)
        assertEquals(0, pull2.pushedCount)

        // 3. Verify Windows rich desktop doc is protected (not plain-editable), then losslessly append & add a number
        val existingDiary = store.getDayEntry("2026-12-19", "diary")!!
        assertTrue(!TiptapDocument.isPlainParagraphValue(existingDiary.value))
        val appended = TiptapDocument.appendPlainTextToValue(existingDiary.value, "来自安卓手机的无损追加段落")
        store.upsertDayEntry("2026-12-19", "diary", appended, "2026-12-19T15:00:00Z")
        store.upsertDayEntry("2026-12-19", "running", "5600", "2026-12-19T15:00:00Z")

        val push = engine.syncNow()
        assertTrue("Push failed: ${push.error}", push.ok)
        assertEquals(2, push.pushedCount)
    }
}
