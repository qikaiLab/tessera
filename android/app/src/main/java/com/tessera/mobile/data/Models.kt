package com.tessera.mobile.data

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

val TesseraJson = Json {
    ignoreUnknownKeys = true
    coerceInputValues = true
    encodeDefaults = true
    isLenient = true
    explicitNulls = true
}

@Serializable
data class SectionItem(
    val id: String,
    val name: String = "",
    val type: String = "text",
    val unit: String = "",
    val resident: Boolean = false,
    val order: Int = 0,
    val color: String? = null,
    val numberDefaultMode: String? = null
)

@Serializable
data class DayEntryPayload(
    val value: String = "",
    val updatedAt: String = ""
)

data class DayEntryRecord(
    val date: String,
    val sectionId: String,
    val value: String,
    val updatedAt: String
) {
    val entityId: String get() = "day:$date:$sectionId"
}

@Serializable
data class DateLink(
    val type: String = "single",
    val start: String = "",
    val end: String = ""
)

@Serializable
data class NoteItem(
    val id: String,
    val title: String = "",
    val content: JsonObject = TiptapDocument.emptyDoc(),
    val createdAt: String = "",
    val updatedAt: String = "",
    val pinned: Boolean = false,
    val archived: Boolean = false,
    val fontSize: Int = 14,
    val dateLink: DateLink? = null
) {
    val entityId: String get() = "note:$id"
    val displayTitle: String get() = title.trim().ifEmpty { "无标题便签" }
}

@Serializable
data class CountdownRepeat(
    val unit: String = "year",
    val every: Int = 1
)

@Serializable
data class CountdownItem(
    val id: JsonElement? = null,
    val name: String = "",
    val date: String = "",
    val color: String? = null,
    val repeat: CountdownRepeat? = null,
    val note: String? = null
)

@Serializable
data class FavoriteItem(
    val date: String = "",
    val sectionId: String = "",
    val addedAt: String = ""
) {
    val key: String get() = "$date::$sectionId"
}

@Serializable
data class MetadataPayload(
    val countdowns: List<CountdownItem> = emptyList(),
    val analytics: List<JsonElement> = emptyList(),
    val favorites: List<FavoriteItem> = emptyList()
)

data class SyncAccount(
    val deviceId: String,
    val deviceName: String,
    val serverUrl: String = "",
    val username: String = "",
    val userId: Long? = null,
    val token: String = "",
    val autoSync: Boolean = true,
    val lastSyncedAt: String? = null,
    val lastError: String? = null
) {
    val isSignedIn: Boolean get() = serverUrl.isNotBlank() && token.isNotBlank() && username.isNotBlank()
    val isPlainHttp: Boolean get() = serverUrl.trim().lowercase().startsWith("http://")
}

data class SyncTrackedEntity(
    val entityId: String,
    val baseRev: Long,
    val contentHash: String,
    val deleted: Boolean
)

enum class ThemeMode(val key: String, val label: String) {
    SYSTEM("system", "跟随系统"),
    LIGHT("light", "浅色"),
    DARK("dark", "深色");

    companion object {
        fun fromKey(key: String?): ThemeMode = entries.firstOrNull { it.key == key } ?: SYSTEM
    }
}

object DefaultSections {
    fun list(): List<SectionItem> = listOf(
        SectionItem(id = "diary", name = "日记", type = "text", unit = "", resident = true, order = 0),
        SectionItem(id = "running", name = "今日跑步[m]", type = "number", unit = "m", resident = false, order = 1)
    )
}
