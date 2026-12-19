package com.tessera.mobile.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.concurrent.TimeUnit

class SyncApiException(
    override val message: String,
    val status: Int = 0,
    val code: String = "NETWORK_ERROR"
) : IOException(message)

@Serializable
data class HealthResponse(
    val ok: Boolean = false,
    val service: String = "",
    val protocolVersion: Int = 1,
    val serverTime: String = ""
)

@Serializable
data class AuthUserDto(
    val id: Long,
    val username: String
)

@Serializable
data class AuthResponse(
    val ok: Boolean = false,
    val token: String = "",
    val expiresAt: String = "",
    val user: AuthUserDto? = null,
    val deviceId: String = ""
)

@Serializable
data class RemoteSyncItem(
    val entityId: String,
    val entityType: String,
    val payload: JsonElement? = null,
    val deleted: Boolean = false,
    val contentHash: String = "",
    val clientUpdatedAt: String = "",
    val rev: Long = 0,
    val updatedByDevice: String = ""
)

@Serializable
data class PullResponse(
    val ok: Boolean = false,
    val items: List<RemoteSyncItem> = emptyList(),
    val hasMore: Boolean = false,
    val cursorRev: Long = 0,
    val latestRev: Long = 0,
    val resetRequired: Boolean = false,
    val serverTime: String = ""
)

@Serializable
data class PushMutationDto(
    val entityId: String,
    val entityType: String,
    val baseRev: Long,
    val deleted: Boolean,
    val payload: JsonElement? = null,
    val clientUpdatedAt: String
)

@Serializable
data class PushRequestBody(
    val deviceId: String,
    val mutations: List<PushMutationDto>
)

@Serializable
data class PushResultItem(
    val entityId: String,
    val status: String,
    val rev: Long? = null,
    val contentHash: String? = null,
    val idempotent: Boolean = false,
    val serverItem: RemoteSyncItem? = null
)

@Serializable
data class PushResponse(
    val ok: Boolean = false,
    val results: List<PushResultItem> = emptyList(),
    val latestRev: Long = 0,
    val serverTime: String = ""
)

@Serializable
data class RegisterRequestBody(
    val inviteCode: String,
    val username: String,
    val password: String,
    val deviceId: String,
    val deviceName: String,
    val platform: String = "android"
)

@Serializable
data class LoginRequestBody(
    val username: String,
    val password: String,
    val deviceId: String,
    val deviceName: String,
    val platform: String = "android"
)

class SyncApiClient(
    private val httpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .writeTimeout(20, TimeUnit.SECONDS)
        .build()
) {
    companion object {
        private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()
        private const val MAX_RESPONSE_BYTES = 16 * 1024 * 1024

        fun normalizeServerUrl(raw: String): String {
            val trimmed = raw.trim().trimEnd('/')
            if (trimmed.isEmpty()) throw SyncApiException("请输入同步服务器地址", code = "INVALID_URL")
            val parsed = trimmed.toHttpUrlOrNull()
                ?: throw SyncApiException("服务器地址格式无效，请以 http:// 或 https:// 开头", code = "INVALID_URL")
            if (parsed.scheme != "http" && parsed.scheme != "https") {
                throw SyncApiException("仅支持 http:// 或 https:// 协议", code = "INVALID_URL")
            }
            return parsed.toString().trimEnd('/')
        }
    }

    fun cancelAll() {
        httpClient.dispatcher.cancelAll()
    }

    private suspend fun executeRaw(
        serverUrl: String,
        endpoint: String,
        method: String = "GET",
        token: String? = null,
        jsonBody: String? = null
    ): String = withContext(Dispatchers.IO) {
        val base = normalizeServerUrl(serverUrl)
        val reqBuilder = Request.Builder()
            .url("$base$endpoint")
            .header("Accept", "application/json")
        if (!token.isNullOrBlank()) {
            reqBuilder.header("Authorization", "Bearer $token")
        }
        when (method) {
            "POST" -> reqBuilder.post((jsonBody ?: "{}").toRequestBody(JSON_MEDIA))
            else -> reqBuilder.get()
        }

        val response = try {
            httpClient.newCall(reqBuilder.build()).execute()
        } catch (e: IOException) {
            throw SyncApiException("无法连接同步服务器：${e.message ?: "网络异常"}", code = "NETWORK_ERROR")
        }

        response.use { res ->
            val rawText = readBoundedBody(res)
            val parsedObj = runCatching { TesseraJson.parseToJsonElement(rawText).jsonObject }.getOrNull()
                ?: throw SyncApiException("服务器返回了无法识别的响应（HTTP ${res.code}）", status = res.code, code = "INVALID_RESPONSE")
            val ok = parsedObj["ok"]?.jsonPrimitive?.booleanOrNull == true
            if (!res.isSuccessful || !ok) {
                val errObj = parsedObj["error"] as? JsonObject
                val code = errObj?.get("code")?.jsonPrimitive?.contentOrNull ?: "HTTP_${res.code}"
                val msg = errObj?.get("message")?.jsonPrimitive?.contentOrNull ?: "请求失败（HTTP ${res.code}）"
                throw SyncApiException(msg, status = res.code, code = code)
            }
            rawText
        }
    }

    private fun readBoundedBody(response: okhttp3.Response): String {
        val body = response.body ?: return ""
        val contentLength = body.contentLength()
        if (contentLength > MAX_RESPONSE_BYTES) {
            throw SyncApiException("服务器响应体积超出限制", status = response.code, code = "RESPONSE_TOO_LARGE")
        }
        val stream = body.byteStream()
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        var total = 0
        while (true) {
            val read = stream.read(buffer)
            if (read <= 0) break
            total += read
            if (total > MAX_RESPONSE_BYTES) {
                throw SyncApiException("服务器响应体积超出限制", status = response.code, code = "RESPONSE_TOO_LARGE")
            }
            out.write(buffer, 0, read)
        }
        return out.toString(Charsets.UTF_8.name())
    }

    suspend fun health(serverUrl: String): HealthResponse {
        val raw = executeRaw(serverUrl, "/api/v1/health")
        return TesseraJson.decodeFromString(HealthResponse.serializer(), raw)
    }

    suspend fun register(serverUrl: String, req: RegisterRequestBody): AuthResponse {
        val body = TesseraJson.encodeToString(RegisterRequestBody.serializer(), req)
        val raw = executeRaw(serverUrl, "/api/v1/auth/register", method = "POST", jsonBody = body)
        return TesseraJson.decodeFromString(AuthResponse.serializer(), raw)
    }

    suspend fun login(serverUrl: String, req: LoginRequestBody): AuthResponse {
        val body = TesseraJson.encodeToString(LoginRequestBody.serializer(), req)
        val raw = executeRaw(serverUrl, "/api/v1/auth/login", method = "POST", jsonBody = body)
        return TesseraJson.decodeFromString(AuthResponse.serializer(), raw)
    }

    suspend fun logout(serverUrl: String, token: String) {
        executeRaw(serverUrl, "/api/v1/auth/logout", method = "POST", token = token, jsonBody = "{}")
    }

    suspend fun pullChanges(serverUrl: String, token: String, since: Long, limit: Int = 500): PullResponse {
        val raw = executeRaw(serverUrl, "/api/v1/sync/changes?since=$since&limit=$limit", token = token)
        return TesseraJson.decodeFromString(PullResponse.serializer(), raw)
    }

    suspend fun pushMutations(serverUrl: String, token: String, body: PushRequestBody): PushResponse {
        val rawBody = TesseraJson.encodeToString(PushRequestBody.serializer(), body)
        val raw = executeRaw(serverUrl, "/api/v1/sync/push", method = "POST", token = token, jsonBody = rawBody)
        return TesseraJson.decodeFromString(PushResponse.serializer(), raw)
    }
}
