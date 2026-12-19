package com.tessera.mobile.data

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import java.security.MessageDigest

/**
 * Byte-for-byte compatible canonical JSON + SHA-256 content hashing matching
 * `sync-server/src/crypto.js` and `src/main/sync/syncHash.js`.
 */
object CanonicalHash {
    private val compactJson = Json {
        prettyPrint = false
        explicitNulls = true
    }

    fun canonicalize(element: JsonElement, depth: Int = 0): JsonElement {
        if (depth > 128) throw IllegalArgumentException("JSON nesting too deep")
        return when (element) {
            is JsonArray -> JsonArray(element.map { canonicalize(it, depth + 1) })
            is JsonObject -> {
                val sorted = linkedMapOf<String, JsonElement>()
                for (key in element.keys.sorted()) {
                    sorted[key] = canonicalize(element.getValue(key), depth + 1)
                }
                JsonObject(sorted)
            }
            else -> element
        }
    }

    fun canonicalString(element: JsonElement): String {
        return compactJson.encodeToString(JsonElement.serializer(), canonicalize(element))
    }

    fun sha256Hex(input: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(input.toByteArray(Charsets.UTF_8))
        return buildString(digest.size * 2) {
            for (b in digest) {
                val v = b.toInt() and 0xFF
                append(HEX_CHARS[v ushr 4])
                append(HEX_CHARS[v and 0x0F])
            }
        }
    }

    fun computeEntityContentHash(payload: JsonElement?, deleted: Boolean): String {
        if (deleted || payload == null || payload is JsonNull) return "DELETED"
        return sha256Hex(canonicalString(payload))
    }

    private const val HEX_CHARS = "0123456789abcdef"
}
