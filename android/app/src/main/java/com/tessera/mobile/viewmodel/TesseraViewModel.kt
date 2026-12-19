package com.tessera.mobile.viewmodel

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.tessera.mobile.data.DateLink
import com.tessera.mobile.data.DayEntryRecord
import com.tessera.mobile.data.FavoriteItem
import com.tessera.mobile.data.LoginRequestBody
import com.tessera.mobile.data.MetadataPayload
import com.tessera.mobile.data.NoteItem
import com.tessera.mobile.data.RegisterRequestBody
import com.tessera.mobile.data.SQLiteLocalStore
import com.tessera.mobile.data.SectionItem
import com.tessera.mobile.data.SyncAccount
import com.tessera.mobile.data.SyncApiClient
import com.tessera.mobile.data.SyncEngine
import com.tessera.mobile.data.TesseraLocalStore
import com.tessera.mobile.data.ThemeMode
import com.tessera.mobile.data.TiptapDocument
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.LocalDate
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger

data class TesseraUiState(
    val selectedDate: LocalDate = LocalDate.now(),
    val sections: List<SectionItem> = emptyList(),
    val dayEntries: Map<String, DayEntryRecord> = emptyMap(),
    val allDayEntries: List<DayEntryRecord> = emptyList(),
    val datesWithData: Set<String> = emptySet(),
    val notes: List<NoteItem> = emptyList(),
    val metadata: MetadataPayload = MetadataPayload(),
    val account: SyncAccount = SyncAccount(deviceId = "", deviceName = "Android"),
    val themeMode: ThemeMode = ThemeMode.SYSTEM,
    val syncing: Boolean = false,
    val authBusy: Boolean = false,
    val addedOptionalSections: Set<String> = emptySet()
)

class TesseraViewModel(application: Application) : AndroidViewModel(application) {

    private val store: TesseraLocalStore = SQLiteLocalStore(application)
    private val api = SyncApiClient()
    private val syncEngine = SyncEngine(store, api)
    private val mutationMutex = Mutex()
    private val activeSyncCount = AtomicInteger(0)

    private val _uiState = MutableStateFlow(TesseraUiState())
    val uiState: StateFlow<TesseraUiState> = _uiState.asStateFlow()

    private val _messages = MutableSharedFlow<String>(extraBufferCapacity = 8)
    val messages: SharedFlow<String> = _messages.asSharedFlow()

    private var autoSyncJob: Job? = null
    private var lastForegroundSyncMs: Long = 0L

    init {
        viewModelScope.launch {
            reloadFromDisk()
            val acct = _uiState.value.account
            if (acct.isSignedIn && acct.autoSync) {
                syncNow(silentIfUpToDate = true)
            }
        }
    }

    private fun postMessage(text: String) {
        _messages.tryEmit(text)
    }

    private suspend fun reloadFromDisk(overrideDate: LocalDate? = null) {
        val targetDate = overrideDate ?: _uiState.value.selectedDate
        val dateStr = targetDate.toString()
        val data = withContext(Dispatchers.IO) {
            DiskSnapshot(
                sections = store.getSections(),
                dayEntries = store.getDayEntries(dateStr),
                allDayEntries = store.getAllDayEntries(),
                datesWithData = store.getDatesWithData(),
                notes = store.getNotes(),
                metadata = store.getMetadata(),
                account = store.getAccount(),
                themeMode = store.getThemeMode()
            )
        }
        _uiState.update { current ->
            // If user navigated to a different date while IO was running, keep latest date's entries on next load.
            val finalDate = overrideDate ?: current.selectedDate
            current.copy(
                selectedDate = finalDate,
                sections = data.sections,
                dayEntries = if (finalDate == targetDate) data.dayEntries else current.dayEntries,
                allDayEntries = data.allDayEntries,
                datesWithData = data.datesWithData,
                notes = data.notes,
                metadata = data.metadata,
                account = data.account,
                themeMode = data.themeMode,
                addedOptionalSections = if (overrideDate != null && overrideDate != current.selectedDate) emptySet() else current.addedOptionalSections
            )
        }
    }

    private data class DiskSnapshot(
        val sections: List<SectionItem>,
        val dayEntries: Map<String, DayEntryRecord>,
        val allDayEntries: List<DayEntryRecord>,
        val datesWithData: Set<String>,
        val notes: List<NoteItem>,
        val metadata: MetadataPayload,
        val account: SyncAccount,
        val themeMode: ThemeMode
    )

    fun selectDate(date: LocalDate) {
        val clamped = date.coerceIn(MIN_DATE, MAX_DATE)
        _uiState.update { it.copy(selectedDate = clamped, addedOptionalSections = emptySet()) }
        viewModelScope.launch {
            reloadFromDisk(overrideDate = clamped)
        }
    }

    fun stepDate(days: Long) {
        selectDate(_uiState.value.selectedDate.plusDays(days))
    }

    fun jumpToToday() {
        selectDate(LocalDate.now())
    }

    fun activateOptionalSection(sectionId: String) {
        _uiState.update { it.copy(addedOptionalSections = it.addedOptionalSections + sectionId) }
    }

    fun closeEmptyOptionalSection(sectionId: String) {
        _uiState.update { it.copy(addedOptionalSections = it.addedOptionalSections - sectionId) }
    }

    // ─── Day Entry Mutations (serialized, offline-first, rich-text safe) ─────

    fun savePlainTextEntry(date: String, sectionId: String, plainText: String) {
        viewModelScope.launch {
            var upgradedToAppend = false
            mutationMutex.withLock {
                withContext(Dispatchers.IO) {
                    val existing = store.getDayEntry(date, sectionId)?.value
                    // Guard: if a background sync upgraded this entry to desktop rich text while
                    // the plain editor dialog was open, NEVER wipe desktop formatting.
                    if (!existing.isNullOrBlank() && !TiptapDocument.isPlainParagraphValue(existing)) {
                        if (plainText.isNotBlank()) {
                            val merged = TiptapDocument.appendPlainTextToValue(existing, plainText)
                            store.upsertDayEntry(date, sectionId, merged, Instant.now().toString())
                            upgradedToAppend = true
                        }
                    } else {
                        val serialized = TiptapDocument.plainTextToSerializedDoc(plainText)
                        if (serialized.isEmpty()) {
                            store.deleteDayEntry(date, sectionId)
                        } else {
                            store.upsertDayEntry(date, sectionId, serialized, Instant.now().toString())
                        }
                    }
                    store.incrementWriteSeq()
                }
            }
            reloadFromDisk()
            if (upgradedToAppend) {
                postMessage("检测到电脑端已更新富文本排版，已改为无损追加到末尾")
            }
            scheduleAutoSync()
        }
    }

    fun appendToTextEntry(date: String, sectionId: String, appendText: String) {
        if (appendText.isBlank()) return
        viewModelScope.launch {
            mutationMutex.withLock {
                withContext(Dispatchers.IO) {
                    val existing = store.getDayEntry(date, sectionId)?.value
                    val merged = TiptapDocument.appendPlainTextToValue(existing, appendText)
                    store.upsertDayEntry(date, sectionId, merged, Instant.now().toString())
                    store.incrementWriteSeq()
                }
            }
            reloadFromDisk()
            postMessage("已无损追加到记录末尾")
            scheduleAutoSync()
        }
    }

    fun saveNumberEntry(date: String, sectionId: String, rawNumber: String) {
        val trimmed = rawNumber.trim()
        if (trimmed.isNotEmpty() && trimmed.toDoubleOrNull() == null) {
            postMessage("请输入有效的数字")
            return
        }
        viewModelScope.launch {
            mutationMutex.withLock {
                withContext(Dispatchers.IO) {
                    if (trimmed.isEmpty()) {
                        store.deleteDayEntry(date, sectionId)
                    } else {
                        store.upsertDayEntry(date, sectionId, trimmed, Instant.now().toString())
                    }
                    store.incrementWriteSeq()
                }
            }
            reloadFromDisk()
            scheduleAutoSync()
        }
    }

    fun toggleFavorite(date: String, sectionId: String) {
        viewModelScope.launch {
            mutationMutex.withLock {
                withContext(Dispatchers.IO) {
                    val meta = store.getMetadata()
                    val key = "$date::$sectionId"
                    val exists = meta.favorites.any { it.key == key }
                    val nextFavs = if (exists) {
                        meta.favorites.filterNot { it.key == key }
                    } else {
                        meta.favorites + FavoriteItem(date = date, sectionId = sectionId, addedAt = Instant.now().toString())
                    }
                    // Patch ONLY `favorites` inside raw metadata JSON so desktop countdowns & analytics stay untouched.
                    store.saveMetadataFavorites(nextFavs, Instant.now().toString())
                    store.incrementWriteSeq()
                }
            }
            reloadFromDisk()
            scheduleAutoSync()
        }
    }

    // ─── Note Mutations ──────────────────────────────────────────────────────

    fun createPlainNote(title: String, plainBody: String, dateLinkDate: String? = null) {
        viewModelScope.launch {
            val now = Instant.now().toString()
            val note = NoteItem(
                id = UUID.randomUUID().toString(),
                title = title.trim().ifEmpty { "无标题便签" },
                content = TiptapDocument.plainTextToDoc(plainBody),
                createdAt = now,
                updatedAt = now,
                pinned = false,
                archived = false,
                fontSize = 14,
                dateLink = dateLinkDate?.let { DateLink("single", it, it) }
            )
            mutationMutex.withLock {
                withContext(Dispatchers.IO) {
                    store.upsertNote(note)
                    store.incrementWriteSeq()
                }
            }
            reloadFromDisk()
            postMessage("已新建便签")
            scheduleAutoSync()
        }
    }

    fun updatePlainNote(noteId: String, title: String, plainBody: String) {
        viewModelScope.launch {
            var upgradedToAppend = false
            mutationMutex.withLock {
                withContext(Dispatchers.IO) {
                    val existing = store.getNote(noteId) ?: return@withContext
                    val nextContent = if (!TiptapDocument.isPlainParagraphDoc(existing.content)) {
                        upgradedToAppend = true
                        if (plainBody.isNotBlank()) TiptapDocument.appendPlainText(existing.content, plainBody)
                        else existing.content
                    } else {
                        TiptapDocument.plainTextToDoc(plainBody)
                    }
                    val updated = existing.copy(
                        title = title.trim().ifEmpty { "无标题便签" },
                        content = nextContent,
                        updatedAt = Instant.now().toString()
                    )
                    store.upsertNote(updated)
                    store.incrementWriteSeq()
                }
            }
            reloadFromDisk()
            postMessage(if (upgradedToAppend) "检测到电脑端已更新富文本，已改为无损追加" else "已保存便签")
            scheduleAutoSync()
        }
    }

    fun appendToNote(noteId: String, title: String?, appendText: String) {
        viewModelScope.launch {
            mutationMutex.withLock {
                withContext(Dispatchers.IO) {
                    val existing = store.getNote(noteId) ?: return@withContext
                    val nextContent = if (appendText.isNotBlank()) {
                        TiptapDocument.appendPlainText(existing.content, appendText)
                    } else existing.content
                    val updated = existing.copy(
                        title = title?.trim()?.ifEmpty { "无标题便签" } ?: existing.title,
                        content = nextContent,
                        updatedAt = Instant.now().toString()
                    )
                    store.upsertNote(updated)
                    store.incrementWriteSeq()
                }
            }
            reloadFromDisk()
            postMessage("已无损追加到便签末尾")
            scheduleAutoSync()
        }
    }

    fun toggleNotePinned(noteId: String) {
        viewModelScope.launch {
            mutationMutex.withLock {
                withContext(Dispatchers.IO) {
                    val existing = store.getNote(noteId) ?: return@withContext
                    store.upsertNote(existing.copy(pinned = !existing.pinned, updatedAt = Instant.now().toString()))
                    store.incrementWriteSeq()
                }
            }
            reloadFromDisk()
            scheduleAutoSync()
        }
    }

    fun toggleNoteArchived(noteId: String) {
        viewModelScope.launch {
            mutationMutex.withLock {
                withContext(Dispatchers.IO) {
                    val existing = store.getNote(noteId) ?: return@withContext
                    store.upsertNote(existing.copy(archived = !existing.archived, updatedAt = Instant.now().toString()))
                    store.incrementWriteSeq()
                }
            }
            reloadFromDisk()
            scheduleAutoSync()
        }
    }

    fun deleteNote(noteId: String) {
        viewModelScope.launch {
            mutationMutex.withLock {
                withContext(Dispatchers.IO) {
                    store.deleteNote(noteId)
                    store.incrementWriteSeq()
                }
            }
            reloadFromDisk()
            postMessage("便签已删除")
            scheduleAutoSync()
        }
    }

    // ─── Theme & Sync ────────────────────────────────────────────────────────

    fun setThemeMode(mode: ThemeMode) {
        viewModelScope.launch {
            withContext(Dispatchers.IO) { store.saveThemeMode(mode) }
            _uiState.update { it.copy(themeMode = mode) }
        }
    }

    fun setAutoSync(enabled: Boolean) {
        viewModelScope.launch {
            mutationMutex.withLock {
                withContext(Dispatchers.IO) {
                    store.saveAccount(store.getAccount().copy(autoSync = enabled))
                }
            }
            reloadFromDisk()
            postMessage(if (enabled) "已开启自动同步" else "已切换为手动同步")
        }
    }

    fun testConnection(serverUrl: String) {
        viewModelScope.launch {
            _uiState.update { it.copy(authBusy = true) }
            try {
                val normalized = SyncApiClient.normalizeServerUrl(serverUrl)
                api.health(normalized)
                postMessage("连接成功，服务端在线（$normalized）")
            } catch (e: Exception) {
                postMessage(e.message ?: "连接失败")
            } finally {
                _uiState.update { it.copy(authBusy = false) }
            }
        }
    }

    fun register(serverUrl: String, inviteCode: String, username: String, password: String) {
        viewModelScope.launch {
            _uiState.update { it.copy(authBusy = true) }
            try {
                syncEngine.cancelAndReset()
                val normalized = SyncApiClient.normalizeServerUrl(serverUrl)
                val acct = withContext(Dispatchers.IO) { store.getAccount() }
                val res = api.register(
                    normalized,
                    RegisterRequestBody(
                        inviteCode = inviteCode.trim(),
                        username = username.trim(),
                        password = password,
                        deviceId = acct.deviceId,
                        deviceName = acct.deviceName,
                        platform = "android"
                    )
                )
                val user = res.user ?: throw IllegalStateException("注册响应缺少用户信息")
                withContext(Dispatchers.IO) {
                    store.saveAccount(
                        acct.copy(
                            serverUrl = normalized,
                            username = user.username,
                            userId = user.id,
                            token = res.token,
                            lastError = null
                        )
                    )
                }
                reloadFromDisk()
                syncNow(silentIfUpToDate = false)
            } catch (e: Exception) {
                postMessage(e.message ?: "注册失败")
            } finally {
                _uiState.update { it.copy(authBusy = false) }
            }
        }
    }

    fun login(serverUrl: String, username: String, password: String) {
        viewModelScope.launch {
            _uiState.update { it.copy(authBusy = true) }
            try {
                syncEngine.cancelAndReset()
                val normalized = SyncApiClient.normalizeServerUrl(serverUrl)
                val acct = withContext(Dispatchers.IO) { store.getAccount() }
                val res = api.login(
                    normalized,
                    LoginRequestBody(
                        username = username.trim(),
                        password = password,
                        deviceId = acct.deviceId,
                        deviceName = acct.deviceName,
                        platform = "android"
                    )
                )
                val user = res.user ?: throw IllegalStateException("登录响应缺少用户信息")
                withContext(Dispatchers.IO) {
                    store.saveAccount(
                        acct.copy(
                            serverUrl = normalized,
                            username = user.username,
                            userId = user.id,
                            token = res.token,
                            lastError = null
                        )
                    )
                }
                reloadFromDisk()
                syncNow(silentIfUpToDate = false)
            } catch (e: Exception) {
                postMessage(e.message ?: "登录失败")
            } finally {
                _uiState.update { it.copy(authBusy = false) }
            }
        }
    }

    fun logout() {
        viewModelScope.launch {
            _uiState.update { it.copy(authBusy = true) }
            try {
                autoSyncJob?.cancel()
                val acct = withContext(Dispatchers.IO) { store.getAccount() }
                syncEngine.cancelAndReset()
                withContext(Dispatchers.IO) { store.clearSession() }
                if (acct.isSignedIn) {
                    runCatching { api.logout(acct.serverUrl, acct.token) }
                }
                reloadFromDisk()
                postMessage("已退出云同步，本地记录仍完整保留")
            } finally {
                _uiState.update { it.copy(authBusy = false) }
            }
        }
    }

    fun syncNow(silentIfUpToDate: Boolean = false) {
        viewModelScope.launch {
            activeSyncCount.incrementAndGet()
            _uiState.update { it.copy(syncing = true) }
            try {
                val summary = withContext(Dispatchers.IO) { syncEngine.syncNow() }
                reloadFromDisk()
                if (!summary.ok && !summary.skipped) {
                    postMessage(summary.error ?: "同步失败")
                } else if (summary.ok) {
                    when {
                        summary.conflictNotes.isNotEmpty() ->
                            postMessage("同步完成，发现 ${summary.conflictNotes.size} 处冲突，已保留为「同步冲突副本」便签")
                        summary.pulledCount > 0 || summary.pushedCount > 0 ->
                            postMessage("同步完成：拉取 ${summary.pulledCount} 项，上传 ${summary.pushedCount} 项")
                        !silentIfUpToDate ->
                            postMessage("已是最新数据")
                    }
                }
            } finally {
                val remaining = activeSyncCount.decrementAndGet().coerceAtLeast(0)
                if (remaining == 0) _uiState.update { it.copy(syncing = false) }
            }
        }
    }

    fun onAppResumed() {
        val acct = _uiState.value.account
        if (!acct.isSignedIn || !acct.autoSync) return
        val now = System.currentTimeMillis()
        if (now - lastForegroundSyncMs < 30_000L) return
        lastForegroundSyncMs = now
        syncNow(silentIfUpToDate = true)
    }

    private fun scheduleAutoSync() {
        val acct = _uiState.value.account
        if (!acct.isSignedIn || !acct.autoSync) return
        autoSyncJob?.cancel()
        autoSyncJob = viewModelScope.launch {
            delay(3500L)
            syncNow(silentIfUpToDate = true)
        }
    }

    companion object {
        private val MIN_DATE = LocalDate.of(1900, 1, 1)
        private val MAX_DATE = LocalDate.of(2200, 12, 31)
    }
}
